package org.bolusai.next.meals

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.bolusai.meals.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SqliteMealRepositoryDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withDatabase(run: (String) -> Unit) {
        val name = "synthetic-meals-${UUID.randomUUID()}.db"
        try { run(name) } finally { assertTrue(context.deleteDatabase(name)) }
    }

    @Test fun createEditAndRecoverLatestRevisionAfterRepositoryRestart() = withDatabase { name ->
        val first = SqliteMealRepository(context, name)
        val original = MealRecord("synthetic-draft", 0, MealKind.DRAFT,
            MealContent(name = draftField("Comida sintética"), carbs = draftField("0"),
                fat = DraftField.Missing, basis = NutritionBasis.TOTAL_GRAMS),
            DishReference("synthetic-dish", 4))
        val revisionOne = (first.save(original) as MealSave.Saved).record
        first.close()

        val second = SqliteMealRepository(context, name)
        val recovered = (second.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
        assertEquals(revisionOne, recovered)
        assertEquals(DraftField.Entered("0"), recovered.content.carbs)
        assertEquals(DraftField.Missing, recovered.content.fat)
        assertEquals(DishReference("synthetic-dish", 4), recovered.copiedFrom)
        val revisionTwo = (second.save(recovered.copy(content = recovered.content.copy(
            notes = draftField("revisión sintética")))) as MealSave.Saved).record
        second.close()

        SqliteMealRepository(context, name).use { third ->
            assertEquals(revisionTwo, (third.read(MealKind.DRAFT) as MealRead.Loaded).records.single())
            assertEquals(2, revisionTwo.revision)
        }
    }

    @Test fun identicalRetryIsIdempotentAndStaleCorrectionIsConflict() = withDatabase { name ->
        SqliteMealRepository(context, name).use { repository ->
            val editor = MealRecord("stable-id", 0, MealKind.DISH, MealContent())
            val saved = repository.save(editor) as MealSave.Saved
            assertEquals(saved, repository.save(editor))
            val conflict = repository.save(editor.copy(content = MealContent(name = draftField("cambio"))))
            assertEquals(MealFailure.CONFLICT, (conflict as MealSave.Failed).reason)
            assertEquals(saved.record, (repository.read(MealKind.DISH) as MealRead.Loaded).records.single())
        }
    }

    /** ADR 0081: a list reads last saved first, so the screen can show only the newest; nothing stored changes. */
    @Test fun mealsAreReadLastSavedFirst() = withDatabase { name ->
        SqliteMealRepository(context, name).use { repository ->
            val a = (repository.save(MealRecord("b-first", 0, MealKind.DRAFT, MealContent())) as MealSave.Saved).record
            repository.save(MealRecord("a-second", 0, MealKind.DRAFT, MealContent()))
            repository.save(MealRecord("c-third", 0, MealKind.DRAFT, MealContent()))
            assertEquals(listOf("c-third", "a-second", "b-first"),
                (repository.read(MealKind.DRAFT) as MealRead.Loaded).records.map { it.id })
            // Saving again moves a meal to the top.
            repository.save(a.copy(content = MealContent(name = draftField("otra vez"))))
            assertEquals(listOf("b-first", "c-third", "a-second"),
                (repository.read(MealKind.DRAFT) as MealRead.Loaded).records.map { it.id })
        }
    }

    @Test fun unknownPreVersionedDatabaseFailsClosedInsteadOfPretendingEmpty() = withDatabase { name ->
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use {
            it.execSQL("CREATE TABLE unknown_legacy_table(value TEXT)")
        }
        SqliteMealRepository(context, name).use { repository ->
            assertEquals(MealFailure.UNSUPPORTED_SCHEMA,
                (repository.read(MealKind.DRAFT) as MealRead.Failed).reason)
        }
    }

    @Test fun selectionSurvivesRestartAndStaysPinnedUntilExplicitReselection() = withDatabase { name ->
        val first = SqliteMealRepository(context, name)
        assertEquals(MealSelection.Missing, first.readSelection())
        val original = (first.save(MealRecord("selected", 0, MealKind.DRAFT,
            MealContent(carbs = draftField("0"), notes = draftField("  exacto  ")),
            DishReference("source", 7))) as MealSave.Saved).record
        assertEquals(MealSelection.Reviewed(original, original), first.select(original))
        assertEquals(first.readSelection(), first.select(original))
        first.close()
        SqliteMealRepository(context, name).use { reopened ->
            assertEquals(MealSelection.Reviewed(original, original), reopened.readSelection())
            val latest = (reopened.save(original.copy(content = original.content.copy(
                carbs = draftField("texto nuevo")))) as MealSave.Saved).record
            val obsolete = MealSelection.Reviewed(original, latest)
            assertEquals(obsolete, reopened.readSelection())
            assertEquals(MealSelection.Failed(MealFailure.CONFLICT), reopened.select(original))
            assertEquals(obsolete, reopened.readSelection())
            assertEquals(MealSelection.Failed(MealFailure.CONFLICT),
                reopened.select(latest.copy(content = MealContent())))
            assertEquals(MealSelection.Reviewed(latest, latest), reopened.select(latest))
            assertFalse(reopened.readSelection().allowsCalculation)
            assertFalse(reopened.readSelection().allowsTreatment)
        }
    }

    @Test fun selectionSaveFailureRollsBackAndReadFailureIsNotMissing() = withDatabase { name ->
        val repository = SqliteMealRepository(context, name)
        val record = (repository.save(MealRecord("dish", 0, MealKind.DISH, MealContent())) as MealSave.Saved).record
        repository.select(record)
        val latest = (repository.save(record.copy(content = MealContent(name = draftField("nuevo")))) as MealSave.Saved).record
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("CREATE TRIGGER fail_selection BEFORE UPDATE ON meal_selection BEGIN SELECT RAISE(ABORT, 'synthetic'); END")
        }
        assertEquals(MealSelection.Failed(MealFailure.SAVE_FAILED), repository.select(latest))
        assertEquals(MealSelection.Reviewed(record, latest), repository.readSelection())
        repository.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE meal_selection")
        }
        SqliteMealRepository(context, name).use {
            assertEquals(MealSelection.Failed(MealFailure.READ_FAILED), it.readSelection())
        }
    }

    @Test fun clearingMissingCurrentAndObsoleteSelectionIsDurableAndKeepsTheCurrentRevisions() = withDatabase { name ->
        lateinit var original: MealRecord
        lateinit var latest: MealRecord
        lateinit var dish: MealRecord
        SqliteMealRepository(context, name).use { repository ->
            repeat(2) { assertEquals(MealSelection.Missing, repository.clearSelection()) }
            original = (repository.save(MealRecord("clear-draft", 0, MealKind.DRAFT,
                MealContent(carbs = draftField("0"), notes = draftField("  exacto  ")),
                DishReference("clear-dish", 1))) as MealSave.Saved).record
            dish = (repository.save(MealRecord("clear-dish", 0, MealKind.DISH,
                MealContent(name = draftField("Plato sintético")))) as MealSave.Saved).record
            repository.select(dish)
            assertEquals(MealSelection.Missing, repository.clearSelection())
            repository.select(original)
            latest = (repository.save(original.copy(content = original.content.copy(
                notes = draftField("revisión")))) as MealSave.Saved).record
            // The pinned revision stays while pinned, next to the latest one.
            assertEquals(listOf(1L, 2L), revisions(name, "clear-draft"))
            assertEquals(MealSelection.Reviewed(original, latest), repository.readSelection())
            repeat(2) { assertEquals(MealSelection.Missing, repository.clearSelection()) }
            // Unpinned, the older revision is no longer kept.
            assertEquals(listOf(2L), revisions(name, "clear-draft"))
        }
        SqliteMealRepository(context, name).use { reopened ->
            assertEquals(MealSelection.Missing, reopened.readSelection())
            assertFalse(reopened.readSelection().allowsCalculation)
            assertFalse(reopened.readSelection().allowsTreatment)
            assertEquals(listOf(latest), (reopened.read(MealKind.DRAFT) as MealRead.Loaded).records)
            assertEquals(listOf(dish), (reopened.read(MealKind.DISH) as MealRead.Loaded).records)
            assertEquals(MealSelection.Reviewed(latest, latest), reopened.select(latest))
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT id, revision, carbs, fat, notes, source_id, source_revision FROM meal_revisions ORDER BY id, revision", null).use {
                assertEquals(2, it.count)
                assertTrue(it.moveToPosition(1))
                assertEquals(original.id, it.getString(0)); assertEquals(2L, it.getLong(1))
                assertEquals("0", it.getString(2)); assertTrue(it.isNull(3))
                assertEquals("revisión", it.getString(4))
                assertEquals("clear-dish", it.getString(5)); assertEquals(1L, it.getLong(6))
            }
        }
    }

    @Test fun failedClearRollsBackAndRetryCanRemoveSelectionAfterRestart() = withDatabase { name ->
        lateinit var record: MealRecord
        SqliteMealRepository(context, name).use { repository ->
            record = (repository.save(MealRecord("clear-failure", 0, MealKind.DISH, MealContent())) as MealSave.Saved).record
            repository.select(record)
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                // Fail after deletion to exercise transaction rollback, not just a rejected precondition.
                it.execSQL("CREATE TRIGGER fail_clear AFTER DELETE ON meal_selection BEGIN SELECT RAISE(ABORT, 'synthetic'); END")
            }
            assertEquals(MealSelection.Failed(MealFailure.SAVE_FAILED), repository.clearSelection())
            assertEquals(MealSelection.Reviewed(record, record), repository.readSelection())
        }
        SqliteMealRepository(context, name).use { reopened ->
            assertEquals(MealSelection.Reviewed(record, record), reopened.readSelection())
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("DROP TRIGGER fail_clear")
            }
            assertEquals(MealSelection.Missing, reopened.clearSelection())
            assertEquals(listOf(record), (reopened.read(MealKind.DISH) as MealRead.Loaded).records)
        }
        SqliteMealRepository(context, name).use { assertEquals(MealSelection.Missing, it.readSelection()) }
    }

    /** Stored revision numbers of [id], oldest first, read directly from the file. */
    private fun revisions(name: String, id: String): List<Long> =
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT revision FROM meal_revisions WHERE id = ? ORDER BY revision", arrayOf(id)).use {
                buildList { while (it.moveToNext()) add(it.getLong(0)) }
            }
        }

    private fun execute(name: String, sql: String) =
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL(sql)
        }

    @Test fun migrationFromV1KeepsOnlyTheLatestRevisionAndBackupCanBeRestored() = withDatabase { name ->
        withDatabase { backup ->
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
                // Frozen v1 schema, independent of the production onCreate implementation.
                db.execSQL("""
                    CREATE TABLE meal_revisions (
                        id TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision > 0),
                        schema_version INTEGER NOT NULL CHECK(schema_version = 1),
                        kind TEXT NOT NULL CHECK(kind IN ('DRAFT','DISH')),
                        basis TEXT NOT NULL CHECK(basis IN ('UNSPECIFIED','TOTAL_GRAMS')),
                        name TEXT, carbs TEXT, fat TEXT, protein TEXT, fiber TEXT, notes TEXT,
                        source_id TEXT, source_revision INTEGER,
                        PRIMARY KEY(id, revision),
                        CHECK((source_id IS NULL AND source_revision IS NULL) OR
                            (kind = 'DRAFT' AND source_id IS NOT NULL AND source_revision > 0))
                    )
                """.trimIndent())
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('v1',1,1,'DRAFT','UNSPECIFIED','0')")
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('v1',2,1,'DRAFT','UNSPECIFIED','  nuevo  ')")
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('v1-other',1,1,'DISH','UNSPECIFIED','otro')")
                db.version = 1
            }
            context.getDatabasePath(name).copyTo(context.getDatabasePath(backup))
            for (database in listOf(name, backup)) {
                SqliteMealRepository(context, database).use { migrated ->
                    assertEquals(MealSelection.Missing, migrated.readSelection())
                    val latest = (migrated.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
                    assertEquals(2, latest.revision)
                    assertEquals(draftField("  nuevo  "), latest.content.carbs)
                    assertEquals(DraftField.Missing, latest.content.fat)
                    assertEquals(draftField("otro"), (migrated.read(MealKind.DISH) as MealRead.Loaded).records.single().content.carbs)
                    assertEquals(MealSelection.Reviewed(latest, latest), migrated.select(latest))
                    // The next number follows the latest one, never a removed one.
                    assertEquals(3L, (migrated.save(latest.copy(content = latest.content.copy(fat = draftField("0"))))
                        as MealSave.Saved).record.revision)
                }
                SQLiteDatabase.openDatabase(context.getDatabasePath(database).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    assertEquals(5, db.version)
                    db.rawQuery("SELECT revision, carbs, restored_from FROM meal_revisions WHERE id='v1' ORDER BY revision", null).use {
                        // Revision 2 stays while pinned for Bolo; revision 1 was removed by the migration.
                        assertEquals(2, it.count)
                        assertTrue(it.moveToFirst()); assertEquals(2L, it.getLong(0))
                        assertEquals("  nuevo  ", it.getString(1)); assertTrue(it.isNull(2))
                        assertTrue(it.moveToNext()); assertEquals(3L, it.getLong(0))
                    }
                }
            }
        }
    }

    /** Frozen v2 schema, independent of the production onCreate implementation. */
    private fun createV2(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE meal_revisions (
                id TEXT NOT NULL, revision INTEGER NOT NULL CHECK(revision > 0),
                schema_version INTEGER NOT NULL CHECK(schema_version = 1),
                kind TEXT NOT NULL CHECK(kind IN ('DRAFT','DISH')),
                basis TEXT NOT NULL CHECK(basis IN ('UNSPECIFIED','TOTAL_GRAMS')),
                name TEXT, carbs TEXT, fat TEXT, protein TEXT, fiber TEXT, notes TEXT,
                source_id TEXT, source_revision INTEGER,
                PRIMARY KEY(id, revision),
                CHECK((source_id IS NULL AND source_revision IS NULL) OR
                    (kind = 'DRAFT' AND source_id IS NOT NULL AND source_revision > 0))
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE meal_selection (
                slot INTEGER PRIMARY KEY CHECK(slot = 1),
                id TEXT NOT NULL, revision INTEGER NOT NULL,
                FOREIGN KEY(id, revision) REFERENCES meal_revisions(id, revision)
            )
        """.trimIndent())
    }

    @Test fun migrationFromV2KeepsTheLatestAndThePinnedRevisionAndBackupCanBeRestored() = withDatabase { name ->
        withDatabase { backup ->
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
                createV2(db)
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs,source_id,source_revision) VALUES ('v2',1,1,'DRAFT','UNSPECIFIED','0','v2-dish',3)")
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs,fat,source_id,source_revision) VALUES ('v2',2,1,'DRAFT','TOTAL_GRAMS','  nuevo  ','0','v2-dish',3)")
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs,source_id,source_revision) VALUES ('v2',3,1,'DRAFT','UNSPECIFIED','tercera','v2-dish',3)")
                db.execSQL("INSERT INTO meal_selection(slot,id,revision) VALUES (1,'v2',2)")
                db.version = 2
            }
            context.getDatabasePath(name).copyTo(context.getDatabasePath(backup))
            for (database in listOf(name, backup)) {
                SqliteMealRepository(context, database).use { migrated ->
                    // The repository opens (and migrates) the database on first use.
                    val selection = migrated.readSelection() as MealSelection.Reviewed
                    assertEquals(listOf(2L, 3L), revisions(database, "v2"))
                    assertEquals(2, selection.snapshot.revision)
                    assertEquals(draftField("  nuevo  "), selection.snapshot.content.carbs)
                    assertEquals(draftField("0"), selection.snapshot.content.fat)
                    assertTrue(selection.obsolete)
                    val latest = (migrated.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
                    assertEquals(latest, selection.latest)
                    assertEquals(DishReference("v2-dish", 3), latest.copiedFrom)
                    assertNull(latest.restoredFrom)
                    // A new save keeps only itself and the pinned revision; choosing it unpins and removes revision 2.
                    val saved = (migrated.save(latest.copy(content = latest.content.copy(notes = draftField("cuarta"))))
                        as MealSave.Saved).record
                    assertEquals(4L, saved.revision)
                    assertEquals(listOf(2L, 4L), revisions(database, "v2"))
                    assertEquals(MealSelection.Reviewed(saved, saved), migrated.select(saved))
                    assertEquals(listOf(4L), revisions(database, "v2"))
                }
                SQLiteDatabase.openDatabase(context.getDatabasePath(database).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    assertEquals(5, db.version)
                    db.rawQuery("SELECT id, revision FROM meal_selection", null).use {
                        assertTrue(it.moveToFirst()); assertEquals("v2", it.getString(0)); assertEquals(4L, it.getLong(1))
                    }
                }
            }
        }
    }

    @Test fun invalidV2RowRollsBackMigrationAndFailsClosed() = withDatabase { name ->
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            createV2(db)
            // A row the v2 schema allowed but the decoder rejects: unknown record schema.
            db.execSQL("DROP TABLE meal_selection")
            db.execSQL("ALTER TABLE meal_revisions RENAME TO old_revisions")
            db.execSQL("CREATE TABLE meal_revisions AS SELECT * FROM old_revisions")
            db.execSQL("DROP TABLE old_revisions")
            db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis) VALUES ('bad',1,9,'DRAFT','UNSPECIFIED')")
            db.execSQL("CREATE TABLE meal_selection (slot INTEGER PRIMARY KEY, id TEXT NOT NULL, revision INTEGER NOT NULL)")
            db.version = 2
        }
        SqliteMealRepository(context, name).use {
            assertEquals(MealFailure.UNSUPPORTED_SCHEMA, (it.read(MealKind.DRAFT) as MealRead.Failed).reason)
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(2, db.version)
            db.rawQuery("SELECT * FROM meal_revisions", null).use { assertEquals(-1, it.getColumnIndex("restored_from")) }
        }
    }

    /** Frozen v3 schema (restoration provenance, ADR 0011), independent of the production onCreate implementation. */
    private fun createV3(db: SQLiteDatabase) {
        createV2(db)
        db.execSQL("ALTER TABLE meal_revisions ADD COLUMN restored_from INTEGER CHECK(restored_from IS NULL OR " +
            "(restored_from > 0 AND restored_from < revision - 1))")
    }

    @Test fun migrationFromV3KeepsLegacyRestorationProvenanceAsAFactAndNewSavesNeverCarryIt() = withDatabase { name ->
        withDatabase { backup ->
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
                createV3(db)
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('v3',1,1,'DISH','UNSPECIFIED','0')")
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('v3',2,1,'DISH','UNSPECIFIED','nuevo')")
                db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs,restored_from) VALUES ('v3',3,1,'DISH','UNSPECIFIED','0',1)")
                db.version = 3
            }
            context.getDatabasePath(name).copyTo(context.getDatabasePath(backup))
            for (database in listOf(name, backup)) {
                SqliteMealRepository(context, database).use { migrated ->
                    // The repository opens (and migrates) the database on first use.
                    val latest = (migrated.read(MealKind.DISH) as MealRead.Loaded).records.single()
                    assertEquals(listOf(3L), revisions(database, "v3"))
                    // The restored-from number names a revision that is no longer stored; it is only a recorded fact.
                    assertEquals(1L, latest.restoredFrom)
                    assertEquals(draftField("0"), latest.content.carbs)
                    assertEquals(MealSelection.Reviewed(latest, latest), migrated.select(latest))
                    assertEquals(MealSave.Failed(MealFailure.INVALID_RECORD),
                        migrated.save(latest.copy(content = MealContent(name = draftField("con origen")))))
                    val drafts = MealDrafts(migrated, MealIds { error("unused") })
                    val saved = (drafts.save(drafts.change(latest, MealContent(name = draftField("cambio")), latest))
                        as MealSave.Saved).record
                    assertEquals(4L, saved.revision)
                    assertNull(saved.restoredFrom)
                }
                SQLiteDatabase.openDatabase(context.getDatabasePath(database).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                    assertEquals(5, db.version)
                }
            }
        }
    }

    @Test fun migrationFromV4KeepsEveryMealAsTotalsAndFoodsSurviveARestart() = withDatabase { name ->
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            createV3(db)
            SqliteMealRepository.V4_TRIGGERS.forEach(db::execSQL)
            db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('v4',1,1,'DRAFT','TOTAL_GRAMS','40')")
            db.version = 4
        }
        val foods = listOf(MealFood(draftField("Pan"), draftField("1 rebanada"), draftField("12.5")),
            MealFood(draftField("Leche\tentera"), carbs = draftField("9.6"), fat = draftField("3")))
        SqliteMealRepository(context, name).use { migrated ->
            val v4 = (migrated.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
            // ADR 0043: a meal saved before foods existed is a meal of totals, exactly as it was.
            assertNull(v4.content.foods)
            assertEquals(draftField("40"), v4.content.carbs)
            val saved = (migrated.save(v4.copy(content = MealFoods.withFoods(v4.content, foods))) as MealSave.Saved).record
            assertEquals(draftField("22.1"), saved.content.carbs)
            assertEquals(DraftField.Missing, saved.content.fat)
        }
        SqliteMealRepository(context, name).use { reopened ->
            val record = (reopened.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
            assertEquals(foods, record.content.foods)
            assertEquals(listOf(2L), revisions(name, "v4"))
            val emptied = (reopened.save(record.copy(content = MealFoods.withFoods(record.content, emptyList())))
                as MealSave.Saved).record
            assertEquals(emptyList<MealFood>(), (reopened.read(MealKind.DRAFT) as MealRead.Loaded).records.single().content.foods)
            assertEquals(DraftField.Missing, emptied.content.carbs)
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(5, db.version)
        }
    }

    @Test fun saveKeepsOnlyTheCurrentRevisionAndNumbersAreNeverReused() = withDatabase { name ->
        SqliteMealRepository(context, name).use { repository ->
            var record = (repository.save(MealRecord("keep", 0, MealKind.DISH, MealContent(carbs = draftField("1")))) as MealSave.Saved).record
            repeat(3) { step ->
                record = (repository.save(record.copy(content = MealContent(carbs = draftField("${step + 2}")))) as MealSave.Saved).record
                assertEquals(listOf(record.revision), revisions(name, "keep"))
            }
            assertEquals(4L, record.revision)
            // An identical retry of the last save is the same revision, not another one.
            val editor = record.copy(revision = 3, content = record.content)
            assertEquals(MealSave.Saved(record), repository.save(editor))
            // A stale form based on a removed revision is a conflict.
            assertEquals(MealSave.Failed(MealFailure.CONFLICT),
                repository.save(record.copy(revision = 2, content = MealContent(name = draftField("viejo")))))
            assertEquals(listOf(4L), revisions(name, "keep"))
        }
    }

    @Test fun triggersAllowRemovingOnlyRevisionsThatAreNeitherLatestNorPinned() = withDatabase { name ->
        SqliteMealRepository(context, name).use { repository ->
            val first = (repository.save(MealRecord("guard", 0, MealKind.DRAFT, MealContent(carbs = draftField("0")))) as MealSave.Saved).record
            repository.select(first)
            val second = (repository.save(first.copy(content = MealContent(carbs = draftField("1")))) as MealSave.Saved).record
            assertEquals(listOf(1L, 2L), revisions(name, "guard"))
            fun rejected(sql: String) = assertThrows(sql, android.database.SQLException::class.java) { execute(name, sql) }
            rejected("DELETE FROM meal_revisions WHERE id = 'guard' AND revision = 2")
            rejected("DELETE FROM meal_revisions WHERE id = 'guard' AND revision = 1")
            rejected("UPDATE meal_revisions SET carbs = 'otro' WHERE id = 'guard' AND revision = 2")
            rejected("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis) VALUES ('guard',4,1,'DRAFT','UNSPECIFIED')")
            rejected("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis) VALUES ('fresh',2,1,'DRAFT','UNSPECIFIED')")
            assertEquals(listOf(1L, 2L), revisions(name, "guard"))
            // Unpinned and below the latest, revision 1 may go; the latest never can.
            execute(name, "DELETE FROM meal_selection")
            execute(name, "DELETE FROM meal_revisions WHERE id = 'guard' AND revision = 1")
            rejected("DELETE FROM meal_revisions WHERE id = 'guard'")
            assertEquals(listOf(2L), revisions(name, "guard"))
            assertEquals(listOf(second), (repository.read(MealKind.DRAFT) as MealRead.Loaded).records)
        }
    }

    @Test fun aFailureWhileRemovingOldRevisionsRollsTheSaveBack() = withDatabase { name ->
        SqliteMealRepository(context, name).use { repository ->
            val first = (repository.save(MealRecord("rollback", 0, MealKind.DISH, MealContent(carbs = draftField("0")))) as MealSave.Saved).record
            repository.pruneHook = { throw IllegalStateException("synthetic prune failure") }
            val editor = first.copy(content = MealContent(carbs = draftField("1")))
            assertEquals(MealSave.Failed(MealFailure.SAVE_FAILED), repository.save(editor))
            assertEquals(listOf(1L), revisions(name, "rollback"))
            assertEquals(listOf(first), (repository.read(MealKind.DISH) as MealRead.Loaded).records)
            // Retrying the same form after the failure saves it once.
            repository.pruneHook = null
            val second = (repository.save(editor) as MealSave.Saved).record
            assertEquals(2L, second.revision)
            assertEquals(listOf(2L), revisions(name, "rollback"))
        }
    }

    @Test fun aFailureWhileMigratingLeavesTheOldFileUntouchedAndTheNextOpeningMigrates() = withDatabase { name ->
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name), null).use { db ->
            createV2(db)
            db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('m',1,1,'DRAFT','UNSPECIFIED','0')")
            db.execSQL("INSERT INTO meal_revisions(id,revision,schema_version,kind,basis,carbs) VALUES ('m',2,1,'DRAFT','UNSPECIFIED','1')")
            db.version = 2
        }
        SqliteMealRepository(context, name).use { failing ->
            failing.pruneHook = { throw IllegalStateException("synthetic prune failure") }
            assertTrue(failing.read(MealKind.DRAFT) is MealRead.Failed)
        }
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            assertEquals(2, db.version)
            db.rawQuery("SELECT * FROM meal_revisions", null).use {
                assertEquals(2, it.count); assertEquals(-1, it.getColumnIndex("restored_from"))
            }
        }
        SqliteMealRepository(context, name).use { migrated ->
            assertEquals(2L, (migrated.read(MealKind.DRAFT) as MealRead.Loaded).records.single().revision)
        }
        assertEquals(listOf(2L), revisions(name, "m"))
    }

    @Test fun copiedDraftKeepsItsDishProvenanceAfterTheDishRevisionIsRemoved() = withDatabase { name ->
        SqliteMealRepository(context, name).use { repository ->
            val drafts = MealDrafts(repository, MealIds { "copied-draft" })
            val dish = (repository.save(MealRecord("source-dish", 0, MealKind.DISH,
                MealContent(name = draftField("Plato"), carbs = draftField("40")))) as MealSave.Saved).record
            val copy = (drafts.save(drafts.copyDish(dish)) as MealSave.Saved).record
            assertEquals(DishReference("source-dish", 1), copy.copiedFrom)
            val newerDish = (repository.save(dish.copy(content = dish.content.copy(carbs = draftField("45")))) as MealSave.Saved).record
            assertEquals(listOf(2L), revisions(name, "source-dish"))
            // The reference is a recorded fact: it still names revision 1 and nothing resolves it.
            val stored = (repository.read(MealKind.DRAFT) as MealRead.Loaded).records.single()
            assertEquals(copy, stored)
            assertEquals(draftField("40"), stored.content.carbs)
            val edited = (repository.save(stored.copy(content = stored.content.copy(notes = draftField("nota"))))
                as MealSave.Saved).record
            assertEquals(DishReference("source-dish", 1), edited.copiedFrom)
            assertEquals(MealSelection.Reviewed(edited, edited), repository.select(edited))
            assertEquals(listOf(newerDish), (repository.read(MealKind.DISH) as MealRead.Loaded).records)
        }
    }
}
