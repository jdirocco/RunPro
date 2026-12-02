"""ADR numbering check: unique numbers in docs/adr and matching headings."""

import contextlib
import importlib.machinery
import importlib.util
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch


loader = importlib.machinery.SourceFileLoader("rp", str(Path(__file__).resolve().parents[1] / "rp"))
spec = importlib.util.spec_from_loader(loader.name, loader)
rp = importlib.util.module_from_spec(spec)
loader.exec_module(rp)


class AdrNumberCheckTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.adr_dir = self.root / "docs" / "adr"
        self.adr_dir.mkdir(parents=True)

    def test_unique_adrs_pass(self):
        (self.adr_dir / "0001-first.md").write_text("# ADR 0001: First\n", encoding="utf-8")
        (self.adr_dir / "0002-second.md").write_text("# ADR 0002: Second\n", encoding="utf-8")
        (self.adr_dir / "README.md").write_text("# ADRs\n", encoding="utf-8")
        self.assertEqual([], rp.adr_problems(str(self.adr_dir)))

    def test_duplicate_adr_numbers_fail(self):
        (self.adr_dir / "0022-a.md").write_text("# ADR 0022: A\n", encoding="utf-8")
        (self.adr_dir / "0022-b.md").write_text("# ADR 0022: B\n", encoding="utf-8")
        problems = rp.adr_problems(str(self.adr_dir))
        self.assertEqual(["duplicate ADR number 0022: 0022-a.md, 0022-b.md"], problems)

    def test_duplicate_adr_numbers_with_different_padding_fail(self):
        (self.adr_dir / "0022-a.md").write_text("# ADR 0022: A\n", encoding="utf-8")
        (self.adr_dir / "22-b.md").write_text("# ADR 22: B\n", encoding="utf-8")
        problems = rp.adr_problems(str(self.adr_dir))
        self.assertEqual(["duplicate ADR number 0022: 0022-a.md, 22-b.md"], problems)

    def test_heading_mismatch_fails(self):
        (self.adr_dir / "0027-renamed.md").write_text("# ADR 0022: Old heading\n", encoding="utf-8")
        problems = rp.adr_problems(str(self.adr_dir))
        self.assertEqual(
            ["ADR number mismatch in 0027-renamed.md: filename says 0027, heading says 0022"],
            problems,
        )

    def test_missing_adr_dir_returns_no_problems(self):
        self.assertEqual([], rp.adr_problems(str(self.root / "missing")))

    def test_cmd_check_stops_before_gradle_on_duplicate_adrs(self):
        (self.root / "gradlew").touch()
        (self.adr_dir / "0022-a.md").write_text("# ADR 0022: A\n", encoding="utf-8")
        (self.adr_dir / "0022-b.md").write_text("# ADR 0022: B\n", encoding="utf-8")
        stderr = io.StringIO()
        with patch.object(rp, "ROOT", str(self.root)), \
                patch.object(rp.subprocess, "run") as mock_run, \
                contextlib.redirect_stderr(stderr):
            with self.assertRaises(SystemExit) as result:
                rp.cmd_check([])
        self.assertEqual(1, result.exception.code)
        mock_run.assert_not_called()
        self.assertIn("duplicate ADR number 0022", stderr.getvalue())

    def test_repo_adrs_have_unique_numbers_and_matching_headings(self):
        self.assertEqual([], rp.adr_problems())


if __name__ == "__main__":
    unittest.main()
