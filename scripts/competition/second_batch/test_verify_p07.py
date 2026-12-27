"""Mutation checks use sanitized local receipts. No network or live project is needed."""
from pathlib import Path
import unittest

from verify_p07 import AuditFailure, check, read_bundle

DATA = Path(__file__).resolve().parent / "sample"
if not DATA.is_dir():
    DATA = Path(__file__).resolve().parents[3] / "docs/competition/development/agent-records/2026-12-27-p07/evidence"


class ReceiptBoundary(unittest.TestCase):
    def setUp(self):
        self.sample = read_bundle(DATA)

    def rejected(self):
        with self.assertRaises(AuditFailure):
            check(self.sample)

    def test_evidence(self):
        result = check(self.sample)
        self.assertEqual((result["questions"], result["faults"]), (3, 7))

    def test_no_plan_id_substitution_after_followup(self):
        self.sample["review"]["scopeId"] = self.sample["joint"]["s0"]
        self.rejected()

    def test_cannot_rewrite_a_dispute_as_a_verified_claim(self):
        self.sample["review"]["status"] = "VERIFIED"
        self.rejected()

    def test_restarting_must_not_authorize_external_queries(self):
        self.sample["rerun"]["externalSearch"] = True
        self.rejected()

    def test_an_old_evidence_binding_cannot_survive_a_fork(self):
        self.sample["copy"]["lines"][0]["evidenceIds"] = ["old"]
        self.rejected()

    def test_cannot_mistake_original_for_copy(self):
        self.sample["copy"]["draftId"] = self.sample["draft"]["draftId"]
        self.rejected()

    def test_fabricated_export_does_not_pass(self):
        self.sample["verified"] = "an unrelated paper"
        self.rejected()

    def test_failed_mixed_write_must_not_create_a_revision(self):
        self.sample["draft"]["draftRev"] += 1
        self.rejected()

    def test_an_unrelated_d2_cannot_be_swapped_in(self):
        self.sample["requests"][1]["responseSha256"] = "a" * 64
        self.rejected()

    def test_hidden_query_is_rejected(self):
        self.sample["requests"].append(self.sample["requests"][0])
        self.rejected()

    def test_no_early_acceptance_or_edit(self):
        self.sample["early"]["after"]["draftRev"] += 1
        self.rejected()

    def test_success_is_not_permission_to_adopt_a_conflict(self):
        self.sample["run"]["decisions"][4]["adoptable"] = True
        self.rejected()

    def test_only_rechecking_the_audio_question_is_insufficient(self):
        self.sample["run"]["screenedClaimIds"] = self.sample["run"]["screenedClaimIds"][:1]
        self.rejected()

    def test_no_disconnected_restart(self):
        self.sample["restart"]["scopeId"] = self.sample["restart"]["initialScopeId"]
        self.rejected()

    def test_no_loss_of_original_attribution(self):
        self.sample["pair"]["D2B"]["decisions"][4]["verdict"] = "CONFLICT"
        self.rejected()

    def test_no_duplicate_branch_counts(self):
        self.sample["faults"][1] = self.sample["faults"][0]
        self.rejected()

    def test_missing_event_is_not_a_complete_run(self):
        self.sample["run"]["events"].pop(2)
        self.rejected()

    def test_discounted_retry_is_rejected(self):
        next(row for row in self.sample["faults"] if row["scenario"] == "transient")["run"]["budget"]["requests"] -= 1
        self.rejected()

    def test_cancel_never_adds_documents(self):
        next(row for row in self.sample["faults"] if row["scenario"] == "cancel")["papers"] += 1
        self.rejected()

    def test_early_probe_belongs_to_its_own_run(self):
        self.sample["early"]["runId"] = self.sample["run"]["runId"]
        self.rejected()


if __name__ == "__main__":
    unittest.main()
