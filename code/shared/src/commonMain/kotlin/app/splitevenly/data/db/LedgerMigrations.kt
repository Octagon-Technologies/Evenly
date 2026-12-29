package app.splitevenly.data.db

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

// One transactional path from each exported development schema. Keep the v38 destination
// frozen when adding future migrations. Room validates the final shape before committing.
internal val ledgerMigrations = (1 until 38).map { from ->
    object : Migration(from, 38) {
        override fun migrate(connection: SQLiteConnection) = connection.upgradeTo38(from)
    }
}.toTypedArray<Migration>() + object : Migration(38, 39) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE feedback_outbox ADD COLUMN owner_user_id TEXT")
    }
} + object : Migration(39, 40) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE settlements ADD COLUMN link_id TEXT")
    }
} + object : Migration(40, 41) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE settlements ADD COLUMN extra_subunits INTEGER NOT NULL DEFAULT 0")
    }
} + object : Migration(41, 42) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_blocks (
                id TEXT NOT NULL,
                owner_user_id TEXT NOT NULL,
                blocked_user_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        connection.execSQL("ALTER TABLE feedback_outbox ADD COLUMN report_kind TEXT")
        connection.execSQL("ALTER TABLE feedback_outbox ADD COLUMN report_subject_id TEXT")
        connection.execSQL("ALTER TABLE feedback_outbox ADD COLUMN report_group_id TEXT")
    }
}

private fun SQLiteConnection.upgradeTo38(from: Int) {
    if (from < 2) {
        execSQL("ALTER TABLE users ADD COLUMN venmo_handle TEXT")
        execSQL("ALTER TABLE users ADD COLUMN cashapp_handle TEXT")
        execSQL("ALTER TABLE users ADD COLUMN paypal_handle TEXT")
        execSQL("ALTER TABLE users ADD COLUMN zelle_handle TEXT")
    }
    if (from < 3) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS conflicts (
                id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                added_user_id TEXT NOT NULL,
                triggered_by_user_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                resolved_at INTEGER,
                resolution TEXT,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_conflicts_group_id ON conflicts (group_id)")
        execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_conflicts_expense_id_added_user_id ON conflicts (expense_id, added_user_id)")
    }
    if (from < 4) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS comments (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                body TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_comments_expense_id ON comments (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_comments_group_id ON comments (group_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_comments_user_id ON comments (user_id)")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS receipts (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                uploaded_by TEXT NOT NULL,
                storage_path TEXT NOT NULL,
                url TEXT,
                mime_type TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_receipts_expense_id ON receipts (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_receipts_group_id ON receipts (group_id)")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS expense_history (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                actor_user_id TEXT,
                type TEXT NOT NULL,
                detail TEXT,
                created_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_history_expense_id ON expense_history (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_history_group_id ON expense_history (group_id)")
    }
    if (from < 5) {
        execSQL("ALTER TABLE users ADD COLUMN notify_new_expenses INTEGER NOT NULL DEFAULT 0")
        execSQL("ALTER TABLE users ADD COLUMN notify_payments INTEGER NOT NULL DEFAULT 0")
        execSQL("ALTER TABLE users ADD COLUMN notify_conflict_reminders INTEGER NOT NULL DEFAULT 0")
    }
    if (from < 6) {
        execSQL("ALTER TABLE users ADD COLUMN theme_mode TEXT NOT NULL DEFAULT 'System'")
    }
    if (from < 7) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS receipt_uploads (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                settlement_id TEXT,
                group_id TEXT NOT NULL,
                uploaded_by TEXT NOT NULL,
                file_name TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                storage_path TEXT NOT NULL,
                local_path TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                bytes_uploaded INTEGER NOT NULL,
                status TEXT NOT NULL,
                retry_count INTEGER NOT NULL,
                last_error TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_receipt_uploads_expense_id ON receipt_uploads (expense_id)")
    }
    if (from < 8) {
        // The pre-v8 unique index forbids tombstones next to a re-added member. Keep the
        // original table intact and copy the obligations by id, excluding the obsolete cached
        // remainder. The legacy indexes retain their names, so use fresh names on the copy.
        execSQL("ALTER TABLE shares RENAME TO legacy_shares_v7")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS shares (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                share_owed_subunits INTEGER NOT NULL,
                share_units INTEGER,
                share_percentage REAL,
                share_exact_subunits INTEGER,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_shares_v38_expense_id_user_id ON shares (expense_id, user_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_shares_v38_expense_id ON shares (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_shares_v38_user_id ON shares (user_id)")
        val columns = "id, expense_id, user_id, share_owed_subunits, share_units, share_percentage, " +
            "share_exact_subunits, created_at, updated_at, row_version"
        execSQL("INSERT INTO shares ($columns) SELECT $columns FROM legacy_shares_v7")
        execSQL("ALTER TABLE settlement_allocations ADD COLUMN group_id TEXT NOT NULL DEFAULT ''")
        execSQL("ALTER TABLE settlement_allocations ADD COLUMN row_version INTEGER NOT NULL DEFAULT 1")
        execSQL("CREATE INDEX IF NOT EXISTS index_settlement_allocations_group_id ON settlement_allocations (group_id)")
        // Recover the old allocation's group from its payment or, for a partial pull, its share.
        execSQL(
            """
            UPDATE settlement_allocations SET group_id = COALESCE(
                (SELECT group_id FROM settlements WHERE id = settlement_allocations.settlement_id),
                (SELECT e.group_id FROM shares s JOIN expenses e ON e.id = s.expense_id
                 WHERE s.id = settlement_allocations.share_id), '')
            """.trimIndent(),
        )
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS expense_edit_conflicts (
                id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                base_version INTEGER NOT NULL,
                server_version INTEGER NOT NULL,
                rejected_by TEXT NOT NULL,
                server_actor TEXT,
                rejected_expense TEXT NOT NULL,
                rejected_shares TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                resolved_at INTEGER,
                resolution TEXT,
                resolved_by TEXT,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_edit_conflicts_group_id ON expense_edit_conflicts (group_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_edit_conflicts_expense_id ON expense_edit_conflicts (expense_id)")
    }
    if (from < 9) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS expense_sync_state (
                expense_id TEXT NOT NULL,
                synced_version INTEGER NOT NULL,
                synced_split_version INTEGER NOT NULL,
                PRIMARY KEY(expense_id)
            )
            """.trimIndent(),
        )
    }
    if (from < 10) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS categories (
                id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                key TEXT NOT NULL,
                label TEXT NOT NULL,
                icon TEXT NOT NULL,
                color TEXT NOT NULL,
                sort_order INTEGER NOT NULL,
                is_default INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_categories_group_id ON categories (group_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_categories_group_id_key ON categories (group_id, key)")
    }
    if (from < 11) {
        execSQL("ALTER TABLE expenses ADD COLUMN gratuity_subunits INTEGER NOT NULL DEFAULT 0")
        execSQL("ALTER TABLE expenses ADD COLUMN discount_subunits INTEGER NOT NULL DEFAULT 0")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS expense_items (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                label TEXT NOT NULL,
                quantity INTEGER NOT NULL,
                unit_price_subunits INTEGER NOT NULL,
                line_total_subunits INTEGER NOT NULL DEFAULT 0,
                sort_order INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_items_expense_id ON expense_items (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_items_group_id ON expense_items (group_id)")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS item_claims (
                id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                quantity INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_item_claims_item_id_user_id ON item_claims (item_id, user_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_item_claims_expense_id ON item_claims (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_item_claims_group_id ON item_claims (group_id)")
    }
    if (from < 12) {
        execSQL("ALTER TABLE expenses ADD COLUMN last_editor TEXT")
        if (from >= 8) {
            execSQL("ALTER TABLE expense_edit_conflicts ADD COLUMN server_actor TEXT")
        }
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS item_shares (
                id TEXT NOT NULL,
                item_id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                portion_id TEXT,
                quantity INTEGER NOT NULL,
                added_by TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_item_shares_item_id_user_id ON item_shares (item_id, user_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_item_shares_expense_id ON item_shares (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_item_shares_group_id ON item_shares (group_id)")
    }
    if (from < 13) {
        if (from >= 11) {
            execSQL("ALTER TABLE expense_items ADD COLUMN line_total_subunits INTEGER NOT NULL DEFAULT 0")
            execSQL("UPDATE expense_items SET line_total_subunits = unit_price_subunits * quantity")
        }
    }
    if (from < 14) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS bill_participants (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                done_at INTEGER,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_bill_participants_expense_id ON bill_participants (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_bill_participants_group_id ON bill_participants (group_id)")
    }
    if (from < 15) {
        execSQL("ALTER TABLE users ADD COLUMN preferred_payment_app TEXT")
    }
    if (from < 16) {
        if (from >= 12) {
            execSQL("ALTER TABLE item_shares ADD COLUMN portion_id TEXT")
            execSQL("ALTER TABLE item_shares ADD COLUMN quantity INTEGER NOT NULL DEFAULT 1")
        }
    }
    if (from < 17) {
        execSQL("ALTER TABLE expenses ADD COLUMN title_updated_at INTEGER")
        execSQL("ALTER TABLE expenses ADD COLUMN notes_updated_at INTEGER")
        execSQL("ALTER TABLE expenses ADD COLUMN category_updated_at INTEGER")
        execSQL("ALTER TABLE expenses ADD COLUMN date_updated_at INTEGER")
        execSQL("ALTER TABLE expenses ADD COLUMN split_version INTEGER NOT NULL DEFAULT 1")
        execSQL("ALTER TABLE expenses ADD COLUMN split_updated_by TEXT")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS row_sync_state (
                table_name TEXT NOT NULL,
                row_id TEXT NOT NULL,
                synced_hash INTEGER NOT NULL,
                PRIMARY KEY(table_name,
                row_id)
            )
            """.trimIndent(),
        )
    }
    if (from < 18) {
        if (from >= 9) {
            execSQL("ALTER TABLE expense_sync_state ADD COLUMN synced_split_version INTEGER NOT NULL DEFAULT 1")
        }
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS superseded_notices (
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                dismissed INTEGER NOT NULL,
                PRIMARY KEY(expense_id)
            )
            """.trimIndent(),
        )
    }
    if (from < 19) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS fx_currencies (
                code TEXT NOT NULL,
                name TEXT NOT NULL,
                PRIMARY KEY(code)
            )
            """.trimIndent(),
        )
    }
    if (from < 20) {
        execSQL("ALTER TABLE members ADD COLUMN placeholder_claimed_by TEXT")
    }
    if (from < 21) {
        execSQL("ALTER TABLE users ADD COLUMN created_by TEXT")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS placeholder_claim_answers (
                id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                placeholder_user_id TEXT NOT NULL,
                answered_by_user_id TEXT NOT NULL,
                answered_at INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_placeholder_claim_answers_group_id_placeholder_user_id_answered_by_user_id ON placeholder_claim_answers (group_id, placeholder_user_id, answered_by_user_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_placeholder_claim_answers_group_id ON placeholder_claim_answers (group_id)")
    }
    if (from < 22) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS pending_item_edits (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                item_id TEXT,
                kind TEXT NOT NULL,
                proposed_label TEXT,
                proposed_quantity INTEGER,
                proposed_unit_price_subunits INTEGER,
                previous_label TEXT,
                previous_quantity INTEGER,
                previous_unit_price_subunits INTEGER,
                previous_line_total_subunits INTEGER,
                proposed_by TEXT NOT NULL,
                proposed_at INTEGER NOT NULL,
                decided_at INTEGER,
                decided_by TEXT,
                decision TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_pending_item_edits_expense_id ON pending_item_edits (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_pending_item_edits_group_id ON pending_item_edits (group_id)")
    }
    if (from < 23) {
        if (from >= 22) {
            execSQL("ALTER TABLE pending_item_edits ADD COLUMN previous_line_total_subunits INTEGER")
        }
    }
    if (from < 24) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS expense_blocked_users (
                id TEXT NOT NULL,
                expense_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                blocker_user_id TEXT NOT NULL,
                blocked_user_id TEXT NOT NULL,
                reason TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_blocked_users_expense_id ON expense_blocked_users (expense_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_blocked_users_group_id ON expense_blocked_users (group_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_expense_blocked_users_blocker_user_id ON expense_blocked_users (blocker_user_id)")
    }
    if (from < 25) {
        execSQL("ALTER TABLE expenses ADD COLUMN other_charges_subunits INTEGER NOT NULL DEFAULT 0")
    }
    if (from < 29) {
        execSQL("ALTER TABLE users ADD COLUMN deleted_at INTEGER")
    }
    if (from < 30) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS feedback_outbox (
                id TEXT NOT NULL,
                type TEXT NOT NULL,
                category TEXT NOT NULL,
                message TEXT NOT NULL,
                app_version TEXT,
                created_at INTEGER NOT NULL,
                attempts INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
    }
    if (from < 31) {
        execSQL("ALTER TABLE groups ADD COLUMN deleted_by TEXT")
    }
    if (from < 33) {
        execSQL("ALTER TABLE settlements ADD COLUMN original_settlement_id TEXT")
    }
    if (from < 34) {
        execSQL("ALTER TABLE groups ADD COLUMN kind TEXT NOT NULL DEFAULT 'group'")
    }
    if (from < 35) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS person_links (
                id TEXT NOT NULL,
                owner_user_id TEXT NOT NULL,
                user_id TEXT NOT NULL,
                person_id TEXT NOT NULL,
                kind TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_person_links_owner_user_id ON person_links (owner_user_id)")
    }
    if (from < 36) {
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS payment_proofs (
                id TEXT NOT NULL,
                settlement_id TEXT NOT NULL,
                group_id TEXT NOT NULL,
                uploaded_by TEXT NOT NULL,
                storage_path TEXT NOT NULL,
                url TEXT,
                mime_type TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER,
                row_version INTEGER NOT NULL,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE INDEX IF NOT EXISTS index_payment_proofs_settlement_id ON payment_proofs (settlement_id)")
        execSQL("CREATE INDEX IF NOT EXISTS index_payment_proofs_group_id ON payment_proofs (group_id)")
        if (from >= 7) execSQL("ALTER TABLE receipt_uploads ADD COLUMN settlement_id TEXT")
    }
    if (from < 37) {
        execSQL("ALTER TABLE groups ADD COLUMN merged_into_group_id TEXT")
        execSQL("ALTER TABLE groups ADD COLUMN split_back_at INTEGER")
        execSQL(
            """
            CREATE TABLE IF NOT EXISTS group_suggestion_dismissals (
                id TEXT NOT NULL,
                owner_user_id TEXT NOT NULL,
                people_key TEXT NOT NULL,
                kind TEXT NOT NULL,
                seen_expense_ids TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                row_version INTEGER NOT NULL,
                deleted_at INTEGER,
                PRIMARY KEY(id)
            )
            """.trimIndent(),
        )
        execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_group_suggestion_dismissals_owner_user_id_people_key ON group_suggestion_dismissals (owner_user_id, people_key)")
    }
    if (from < 38) {
        execSQL("ALTER TABLE members ADD COLUMN joined_by_link_at INTEGER")
    }
}
