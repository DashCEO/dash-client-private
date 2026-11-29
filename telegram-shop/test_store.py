import sqlite3
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from unittest.mock import patch

from store import ADMIN_ID, Store, StoreError

TEST_PROMOS = ("DemoOne", "DemoTwo", "DemoThree")


class StoreTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.path = Path(self.temporary.name) / "state.sqlite3"
        self.store = Store(self.path, promo_codes=TEST_PROMOS)
        self.store.accept_terms(123)

    def tearDown(self):
        self.store.close()
        self.temporary.cleanup()

    def approved_order(self, user_id=123, at=100):
        self.store.accept_terms(user_id)
        order = self.store.order_for(user_id, user_id, now=at)
        error = self.store.validate_checkout(
            order.payload, user_id, "XTR", order.amount, query_id=f"query-{user_id}", now=at + 1
        )
        self.assertIsNone(error)
        return order

    def paid_order(self, user_id=123, at=100, charge="charge-1"):
        order = self.approved_order(user_id, at)
        result = self.store.accept_payment(
            order.payload, user_id, "XTR", order.amount, charge, now=at + 2
        )
        self.assertFalse(result.duplicate)
        return order

    def test_requires_terms_and_reuses_open_order(self):
        with self.assertRaises(StoreError):
            self.store.order_for(456, 456, now=100)
        order = self.store.order_for(123, 123, now=100)
        self.assertEqual(order.amount, 116)
        self.assertLessEqual(len(order.payload.encode()), 128)
        self.assertEqual(order.id, self.store.order_for(123, 123, now=110).id)

    def test_promo_is_case_insensitive_and_survives_restart(self):
        old = self.store.order_for(123, 123, now=100)
        self.assertEqual("DemoOne", self.store.set_promo(123, " dEmOoNe "))
        self.store.set_offset(900)
        self.store.close()
        self.store = Store(self.path, promo_codes=TEST_PROMOS)
        self.assertEqual("DemoOne", self.store.get_promo(123))
        self.assertTrue(self.store.has_accepted_terms(123))
        self.assertEqual(900, self.store.get_offset())
        self.store.set_offset(899)
        self.assertEqual(900, self.store.get_offset())
        current = self.store.order_for(123, 123, now=105)
        self.assertEqual(99, current.amount)
        self.assertNotEqual(old.id, current.id)
        self.assertIsNotNone(self.store.validate_checkout(
            old.payload, 123, "XTR", old.amount, query_id="old", now=110
        ))

    def test_invalid_promo_changes_nothing(self):
        self.store.set_promo(123, "demotwo")
        with self.assertRaises(StoreError):
            self.store.set_promo(123, "arbitrary")
        self.assertEqual("DemoTwo", self.store.get_promo(123))

    def test_reapplying_the_same_promo_preserves_the_invoice(self):
        self.store.set_promo(123, "demotwo")
        order = self.store.order_for(123, 123, now=100)
        self.store.set_promo(123, "DEMOtwo")
        self.assertEqual(order.id, self.store.order_for(123, 123, now=101).id)
        self.assertIsNone(self.store.validate_checkout(
            order.payload, 123, "XTR", order.amount, query_id="same-promo", now=102
        ))

    def test_no_default_codes_and_error_does_not_reveal_configured_codes(self):
        empty = Store(Path(self.temporary.name) / "empty.sqlite3")
        try:
            with self.assertRaises(StoreError) as error:
                empty.set_promo(456, TEST_PROMOS[0])
            self.assertEqual("invalid_promo", error.exception.key)
            self.assertNotIn(TEST_PROMOS[0], str(error.exception))
        finally:
            empty.close()
        with self.assertRaises(StoreError) as error:
            self.store.set_promo(123, "not-a-code")
        for code in TEST_PROMOS:
            self.assertNotIn(code, str(error.exception))

    def test_applied_discount_and_open_invoice_survive_removal_of_code(self):
        self.store.set_promo(123, TEST_PROMOS[0])
        pending = self.store.order_for(123, 123, now=100)
        self.store.close()
        self.store = Store(self.path)
        self.assertEqual(TEST_PROMOS[0], self.store.get_promo(123))
        self.assertEqual(pending.id, self.store.order_for(123, 123, now=101).id)
        self.assertEqual(99, self.store.get_order(pending.id).amount)
        self.assertIsNone(self.store.validate_checkout(
            pending.payload, 123, "XTR", pending.amount, query_id="after-config-change", now=102
        ))
        self.store.accept_payment(pending.payload, 123, "XTR", pending.amount, "retained-discount", now=103)
        self.assertTrue(self.store.entitlement(123))

    def test_price_update_replaces_pending_invoice_and_keeps_approved_checkout(self):
        self.store.set_promo(123, "DemoOne")
        self.store.set_promo(456, "DemoOne")
        with patch.multiple("store", BASE_PRICE=99, PROMO_PRICE=84):
            pending = self.store.order_for(123, 123, now=100)
            approved = self.approved_order(456, at=100)
        self.store.close()
        self.store = Store(self.path, promo_codes=TEST_PROMOS)

        current = self.store.order_for(123, 123, now=102)
        self.assertNotEqual(pending.id, current.id)
        self.assertEqual(99, current.amount)
        self.assertEqual("Рахунок застарів.", self.store.validate_checkout(
            pending.payload, 123, "XTR", 84, query_id="old-price", now=103
        ))
        self.assertIsNone(self.store.validate_checkout(
            approved.payload, 456, "XTR", 84, query_id="query-456", now=103
        ))
        self.store.accept_payment(approved.payload, 456, "XTR", 84, "approved-price", now=104)
        self.assertTrue(self.store.entitlement(456))
        self.assertEqual(84, self.store.get_order(approved.id).amount)

    def test_language_defaults_to_uk_and_persists(self):
        self.assertEqual("uk", self.store.get_language(123))
        self.assertEqual("uk", self.store.get_language(999))
        self.store.set_language(123, "ru")
        self.store.close()
        self.store = Store(self.path)
        self.assertEqual("ru", self.store.get_language(123))
        self.store.set_language(123, "uk")
        self.assertEqual("uk", self.store.get_language(123))
        with self.assertRaises(StoreError) as error:
            self.store.set_language(123, "unsupported")
        self.assertEqual("invalid_language", error.exception.key)
        self.assertEqual("uk", self.store.get_language(123))

    def test_language_migration_is_safe_with_simultaneous_connections(self):
        legacy = Path(self.temporary.name) / "legacy.sqlite3"
        with closing(sqlite3.connect(legacy)) as connection, connection:
            connection.execute(
                "CREATE TABLE users(user_id INTEGER PRIMARY KEY, promo TEXT, "
                "waiting_promo INTEGER NOT NULL DEFAULT 0, "
                "accepted_terms INTEGER NOT NULL DEFAULT 0)"
            )
            connection.execute(
                "INSERT INTO users(user_id,promo,waiting_promo,accepted_terms) VALUES (123,?,1,1)",
                (TEST_PROMOS[1],),
            )

        def open_and_read(_):
            store = Store(legacy)
            try:
                return (
                    store.get_language(123),
                    store.get_promo(123),
                    store.has_accepted_terms(123),
                )
            finally:
                store.close()

        with ThreadPoolExecutor(max_workers=4) as pool:
            results = list(pool.map(open_and_read, range(8)))
        self.assertEqual([("uk", TEST_PROMOS[1], True)] * 8, results)
        with closing(sqlite3.connect(legacy)) as connection:
            columns = [row[1] for row in connection.execute("PRAGMA table_info(users)")]
        self.assertEqual(1, columns.count("language"))

    def test_checkout_rejects_user_currency_and_amount(self):
        order = self.store.order_for(123, 123, now=100)
        for user, currency, amount in (
            (456, "XTR", order.amount), (123, "UAH", order.amount), (123, "XTR", order.amount - 1),
        ):
            self.assertIsNotNone(self.store.validate_checkout(
                order.payload, user, currency, amount, query_id="bad", now=110
            ))
        self.assertIsNone(self.store.validate_checkout(
            order.payload, 123, "XTR", order.amount, query_id="good", now=110
        ))

    def test_checkout_is_idempotent_and_prevents_other_payments(self):
        order = self.approved_order()
        second = Store(self.path)
        try:
            self.assertIsNone(second.validate_checkout(
                order.payload, 123, "XTR", order.amount, query_id="query-123", now=105
            ))
            self.assertIsNotNone(second.validate_checkout(
                order.payload, 123, "XTR", order.amount, query_id="another", now=105
            ))
            with self.assertRaises(StoreError):
                second.order_for(123, 123, now=105)
        finally:
            second.close()

    def test_expired_invoice_is_not_approved(self):
        order = self.store.order_for(123, 123, now=100)
        self.assertIsNotNone(self.store.validate_checkout(
            order.payload, 123, "XTR", order.amount, query_id="late", now=1900
        ))
        self.assertNotEqual(order.id, self.store.order_for(123, 123, now=1900).id)

    def test_approved_payment_can_arrive_after_expiry_and_promo_change(self):
        order = self.approved_order()
        self.store.set_promo(123, "demothree")
        self.store.accept_payment(order.payload, 123, "XTR", order.amount, "late-charge", now=3000)
        self.assertTrue(self.store.entitlement(123))
        self.assertEqual("paid", self.store.get_order(order.id).status)

    def test_reject_payment_before_checkout_and_wrong_receipts(self):
        order = self.store.order_for(123, 123, now=100)
        with self.assertRaises(StoreError):
            self.store.accept_payment(order.payload, 123, "XTR", order.amount, "early")
        self.store.validate_checkout(order.payload, 123, "XTR", order.amount, query_id="good", now=110)
        for user, amount, charge in (
            (456, order.amount, "wrong"), (123, order.amount - 1, "wrong"), (123, order.amount, ""),
        ):
            with self.assertRaises(StoreError):
                self.store.accept_payment(order.payload, user, "XTR", amount, charge)
        self.assertFalse(self.store.entitlement(123))

    def test_duplicate_successful_payment_does_not_duplicate_delivery(self):
        order = self.paid_order()
        again = self.store.accept_payment(order.payload, 123, "XTR", order.amount, "charge-1")
        self.assertTrue(again.duplicate)
        self.assertEqual(1, len(self.store.pending_deliveries()))
        self.store.mark_document_sent(123)
        self.assertTrue(self.store.pending_deliveries()[0].document_sent)
        self.store.mark_instructions_sent(123)
        self.assertEqual([], self.store.pending_deliveries())
        self.store.accept_payment(order.payload, 123, "XTR", order.amount, "charge-1")
        self.assertEqual([], self.store.pending_deliveries())

    def test_reused_charge_id_from_different_order_is_rejected(self):
        self.paid_order()
        other = self.approved_order(user_id=456)
        with self.assertRaises(StoreError):
            self.store.accept_payment(other.payload, 456, "XTR", other.amount, "charge-1")
        self.assertFalse(self.store.entitlement(456))

    def test_delivery_retry_survives_restart(self):
        self.paid_order()
        self.store.mark_delivery_failed(123, now=1000)
        self.assertEqual([], self.store.pending_deliveries(now=1001))
        self.store.close()
        self.store = Store(self.path)
        self.assertEqual(1, len(self.store.pending_deliveries(now=1002)))
        self.store.mark_document_sent(123)
        self.store.mark_instructions_sent(123)
        self.store.retry_delivery(123, 777)
        retry = self.store.pending_deliveries()[0]
        self.assertEqual(777, retry.chat_id)
        self.assertFalse(retry.document_sent)

    def test_legacy_free_admin_entitlement_is_removed_on_reopen(self):
        self.paid_order()
        self.store.accept_terms(ADMIN_ID)
        self.store.set_promo(ADMIN_ID, "DemoOne")
        self.store.db.execute(
            "INSERT INTO entitlements(user_id,chat_id,admin_grant) VALUES (?,?,1)",
            (ADMIN_ID, ADMIN_ID),
        )
        self.store.close()
        self.store = Store(self.path, promo_codes=TEST_PROMOS)

        self.assertFalse(self.store.entitlement(ADMIN_ID))
        self.assertTrue(self.store.entitlement(123))
        self.assertEqual([123], [job.user_id for job in self.store.pending_deliveries()])
        self.assertTrue(self.store.has_accepted_terms(ADMIN_ID))
        self.assertEqual(99, self.store.order_for(ADMIN_ID, ADMIN_ID, now=100).amount)

    def test_refund_revokes_entitlement_and_is_idempotent(self):
        order = self.paid_order()
        self.assertEqual("charge-1", self.store.get_order(order.id).charge_id)
        self.store.mark_refunded(order.id)
        self.store.mark_refunded(order.id)
        self.assertFalse(self.store.entitlement(123))
        self.assertEqual([], self.store.pending_deliveries())
        self.assertEqual("refunded", self.store.get_order(order.id).status)
        duplicate = self.store.accept_payment(order.payload, 123, "XTR", order.amount, "charge-1")
        self.assertTrue(duplicate.duplicate)
        self.assertFalse(self.store.entitlement(123))

    def test_extra_charge_is_recorded_and_one_refund_keeps_other_entitlement(self):
        order = self.paid_order()
        extra = self.store.accept_payment(order.payload, 123, "XTR", order.amount, "charge-2")
        self.assertTrue(extra.already_owned)
        self.store.mark_refunded(order.id, "charge-1")
        self.assertTrue(self.store.entitlement(123))
        self.assertEqual("charge-2", self.store.get_order(order.id).charge_id)
        self.store.mark_refunded(order.id, "charge-2")
        self.assertFalse(self.store.entitlement(123))

    def test_legacy_paid_admin_retains_purchase_until_refunded(self):
        order = self.paid_order(user_id=ADMIN_ID)
        self.store.db.execute("UPDATE entitlements SET admin_grant=1 WHERE user_id=?", (ADMIN_ID,))
        self.store.mark_document_sent(ADMIN_ID)
        self.store.close()
        self.store = Store(self.path)
        self.assertTrue(self.store.entitlement(ADMIN_ID))
        self.assertTrue(self.store.pending_deliveries()[0].document_sent)
        self.assertEqual("paid", self.store.get_order(order.id).status)
        self.store.mark_refunded(order.id)
        self.assertFalse(self.store.entitlement(ADMIN_ID))

    def test_legacy_admin_grant_does_not_survive_an_already_refunded_purchase(self):
        order = self.paid_order(user_id=ADMIN_ID)
        self.store.db.execute("UPDATE entitlements SET admin_grant=1 WHERE user_id=?", (ADMIN_ID,))
        self.store.mark_refunded(order.id)
        self.assertTrue(self.store.entitlement(ADMIN_ID))
        self.store.close()
        self.store = Store(self.path)
        self.assertFalse(self.store.entitlement(ADMIN_ID))
        self.assertEqual("refunded", self.store.get_order(order.id).status)

    def test_processed_updates_persist_and_old_ids_are_cleaned_with_offset(self):
        self.store.mark_update_handled(41)
        self.store.mark_update_handled(42)
        self.store.mark_update_handled(42)
        self.store.close()
        self.store = Store(self.path)
        self.assertTrue(self.store.is_update_handled(41))
        self.assertTrue(self.store.is_update_handled(42))
        self.store.set_offset(42)
        self.assertFalse(self.store.is_update_handled(41))
        self.assertTrue(self.store.is_update_handled(42))
        self.store.set_offset(43)
        self.assertFalse(self.store.is_update_handled(42))
        self.store.mark_update_handled(44)
        self.store.set_offset(40)
        self.assertEqual(43, self.store.get_offset())
        self.assertTrue(self.store.is_update_handled(44))

    def test_refunded_payment_notification_validates_owner_amount_and_receipt(self):
        order = self.paid_order()
        for user, currency, amount, charge in (
            (456, "XTR", order.amount, "charge-1"),
            (123, "UAH", order.amount, "charge-1"),
            (123, "XTR", order.amount - 1, "charge-1"),
            (123, "XTR", order.amount, "wrong-charge"),
            (123, "XTR", order.amount, ""),
        ):
            with self.assertRaises(StoreError):
                self.store.accept_refund(order.payload, user, currency, amount, charge)
        self.assertTrue(self.store.entitlement(123))
        self.assertEqual(
            order.id,
            self.store.accept_refund(order.payload, 123, "XTR", order.amount, "charge-1"),
        )
        self.assertFalse(self.store.entitlement(123))
        self.assertEqual(
            order.id,
            self.store.accept_refund(order.payload, 123, "XTR", order.amount, "charge-1"),
        )

    def test_refund_cannot_revoke_another_orders_payment(self):
        first = self.paid_order()
        second = self.paid_order(user_id=456, charge="charge-2")
        with self.assertRaises(StoreError):
            self.store.accept_refund(first.payload, 123, "XTR", first.amount, "charge-2")
        self.assertTrue(self.store.entitlement(123))
        self.assertTrue(self.store.entitlement(456))
        self.assertEqual("paid", self.store.get_order(second.id).status)


if __name__ == "__main__":
    unittest.main()
