package org.bolusai.products

/** The one place the lookup goes: Open Food Facts, a public database that needs no key. Only the code leaves the phone. */
object ProductEndpoint {
    const val HOST = "world.openfoodfacts.org"
    private const val FIELDS = "code,product_name,brands,nutriments,nutrition_data_per,quantity,serving_size"

    fun path(code: ProductCode): String = "/api/v3/product/${code.text}.json?fields=$FIELDS"

    /** Generic on purpose: it names the program and its version and never the person. */
    fun userAgent(version: String): String =
        "BolusAINext/" + version.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in ".-" }.take(32).ifEmpty { "0" }
}

/** What happened with the request, before anyone reads the answer. */
sealed interface ProductExchange {
    data class Answered(val status: Int, val body: String) : ProductExchange

    /** [cause] is one of [ProductCauses]. */
    data class Failed(val cause: String) : ProductExchange
}

fun interface ProductTransport { fun get(code: ProductCode): ProductExchange }

sealed interface LookupResult {
    data class Found(val product: Product) : LookupResult
    data class Failed(val cause: String) : LookupResult
}

class LookUpProduct(private val transport: ProductTransport) {
    fun find(code: ProductCode): LookupResult {
        if (code.inStore) return LookupResult.Failed(ProductCauses.CODE_IN_STORE)
        return when (val exchange = transport.get(code)) {
            is ProductExchange.Failed -> LookupResult.Failed(exchange.cause)
            is ProductExchange.Answered -> ProductAnswers.read(code, exchange.status, exchange.body)
        }
    }
}

/** The contract of the answer (API v3), read strictly: what is not understood is a cause, never a guess. */
object ProductAnswers {
    private const val MAX_TEXT = 120
    private val MILLILITRES = Regex("[0-9]\\s*(ml|cl|dl|l|litros?|litres?|liters?)\\b", RegexOption.IGNORE_CASE)

    fun read(code: ProductCode, status: Int, body: String): LookupResult {
        val answer = Json.read(body) as? Map<*, *>
        val result = (answer?.get("result") as? Map<*, *>)?.get("id")
        fun failed(cause: String) = LookupResult.Failed(cause)
        return when {
            status == 429 -> failed(ProductCauses.RATE_LIMITED)
            status >= 500 -> failed(ProductCauses.SERVER_ERROR)
            result == "product_not_found" && (status == 404 || status == 200) -> failed(ProductCauses.UNKNOWN)
            status != 200 -> failed(ProductCauses.UNEXPECTED_STATUS)
            answer == null -> failed(ProductCauses.NOT_JSON)
            else -> product(code, answer)
        }
    }

    private fun product(asked: ProductCode, answer: Map<*, *>): LookupResult {
        val product = answer["product"] as? Map<*, *> ?: return LookupResult.Failed(ProductCauses.UNEXPECTED_ANSWER)
        val codes = listOf(answer["code"], product["code"]).filterNotNull()
        if (codes.isEmpty()) return LookupResult.Failed(ProductCauses.UNEXPECTED_ANSWER)
        if (codes.any { it !is String || !ProductCodes.same(it, asked.text) }) return LookupResult.Failed(ProductCauses.OTHER_PRODUCT)
        val nutriments = product["nutriments"].let { it as? Map<*, *> ?: if (it == null || it == emptyList<Any?>()) emptyMap<Any?, Any?>() else null }
            ?: return LookupResult.Failed(ProductCauses.UNEXPECTED_ANSWER)
        val quantity = text(product["quantity"])
        val serving = text(product["serving_size"])
        val notices = mutableListOf<ProductNotice>()
        val basis = when (product["nutrition_data_per"]) {
            "100g" -> ProductBasis.GRAMS
            "100ml" -> ProductBasis.MILLILITRES
            "serving" -> {
                notices += ProductNotice.PER_SERVING
                if (serving != null && MILLILITRES.containsMatchIn(serving)) ProductBasis.MILLILITRES else ProductBasis.GRAMS
            }
            else -> { notices += ProductNotice.BASIS_UNKNOWN; ProductBasis.GRAMS }
        }
        if (basis == ProductBasis.GRAMS && quantity != null && MILLILITRES.containsMatchIn(quantity)) {
            notices += ProductNotice.PACKAGE_IN_MILLILITRES
        }
        fun nutrient(name: String) = nutrient(nutriments, name)
        return LookupResult.Found(Product(asked, text(product["product_name"]), text(product["brands"]), quantity, basis,
            ProductChecks.together(ProductValues(nutrient("carbohydrates"), nutrient("fiber"), nutrient("fat"), nutrient("proteins"))),
            notices))
    }

    private fun nutrient(nutriments: Map<*, *>, name: String): Nutrient {
        val raw = when (val value = nutriments["${name}_100g"]) {
            null, "" -> return Nutrient.Missing
            is JsonNumber -> value.text
            is String -> value
            else -> return Nutrient.Rejected(ProductCauses.NOT_USABLE)
        }
        if (nutriments["${name}_unit"] != "g") return Nutrient.Rejected(ProductCauses.WRONG_UNIT)
        // «<» and «~» are how labels write small and rounded amounts; any other sign is not an amount.
        if (nutriments["${name}_modifier"] !in listOf(null, "", "~", "<", "≤")) return Nutrient.Rejected(ProductCauses.NOT_USABLE)
        return Decimals.thousandths(raw)?.let(ProductChecks::one) ?: Nutrient.Rejected(ProductCauses.NOT_USABLE)
    }

    /** One line of a volunteer: no control characters, bounded. */
    private fun text(value: Any?): String? = (value as? String)
        ?.map { if (it.isISOControl() || it.isWhitespace()) ' ' else it }?.joinToString("")?.replace(Regex(" {2,}"), " ")?.trim()
        ?.take(MAX_TEXT)?.trim()?.takeIf { it.isNotEmpty() }
}
