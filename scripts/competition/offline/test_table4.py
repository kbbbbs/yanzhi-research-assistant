import unittest

import table4

HEADER = [(310, "Model Type"), (410, "bsize"), (488, "NLL")]
COLUMNS = [(445, "CIFAR-10"), (510, "ImageNet")]
MODEL = [(310, "Ours 1D local (8l, cat)")]
ROWS = [
    HEADER, COLUMNS, [(445, "(Test)"), (510, "(Validation)")],
    MODEL + [(410, "8"), (445, "5.55"), (510, "-")],
    [(410, "16"), (445, "4.44"), (510, "-")],
    [(410, "64"), (445, "3.33"), (510, "-")],
    [(410, "256"), (445, "2.22"), (510, "-")],
    [(310, "Ours 1D local (cat)"), (410, "256"), (445, "1.11"), (510, "3.75")],
]
CSV = "bsize,NLL_bits_per_dim\r\r\n8,5.55\n16,4.44\n64,3.33\n256,2.22\n"


class Table4Test(unittest.TestCase):
    def test_only_matching_model_can_supply_the_last_point(self):
        target = table4.extract(ROWS)
        self.assertEqual([], table4.compare(target, CSV))
        self.assertEqual([dict(size=256, reference="2.22", supplied="1.11")],
                         table4.compare(target, CSV.replace("2.22", "1.11")))

    def test_abstains_on_duplicate_wrong_split_or_foreign_cell(self):
        for rows in (ROWS+ROWS, ROWS[:6]+ROWS[7:], ROWS[:2]+[[(445, "(Validation)")]]+ROWS[3:],
                     ROWS[:6]+[[(410, "256"), (510, "2.22")]]+ROWS[7:],
                     ROWS[:6]+[ROWS[6]+[(445, "2.22")]]+ROWS[7:]):
            with self.assertRaises(ValueError):
                table4.extract(rows)

    def test_refuse_csv_rows_without_exact_schema_order_and_precision(self):
        for text in (CSV.replace("bsize","window"), CSV.replace("64,", "16,"),
                     CSV.replace("2.22","2.220"), CSV+"256,1.11\n", CSV.replace("2.22","NaN")):
            with self.assertRaises(ValueError):
                table4.compare(table4.extract(ROWS), text)
