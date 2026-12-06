package org.bolusai.next.ui

/**
 * ADR 0081: how many entries a list that grows with use shows by default (Historial, basal, Comidas guardadas, Mis
 * platos, resolved ISF suggestions); the rest is reached by searching. A display size, not a clinical window: it never
 * changes what is stored, counted or summed.
 */
internal object RecentList {
    const val SIZE = 10
}
