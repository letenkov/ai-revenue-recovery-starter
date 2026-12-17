"""Verify the UAT bundle without modifying the developer's checkout or starting Docker."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]


class PrepareUatTest(unittest.TestCase):
    def test_materials_match_build_and_existing_session_is_untouched(self):
        with tempfile.TemporaryDirectory() as directory:
            repo = Path(directory) / "repo"
            subprocess.run(["git", "clone", "-q", "--local", "--no-hardlinks", str(ROOT), str(repo)],
                           check=True)
            # Exercise the working script even before it is committed.
            shutil.copy2(ROOT / "scripts/prepare_uat.sh", repo / "scripts/prepare_uat.sh")
            revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=repo, text=True).strip()
            generator = Path("scripts/uat_receipts.py")
            template = Path("docs/07-quality/09-uat-record.md")

            def committed(name):
                return subprocess.check_output(["git", "show", f"{revision}:{name}"], cwd=repo)

            def prepare():
                path = subprocess.check_output(["./scripts/prepare_uat.sh"], cwd=repo, text=True)
                return Path(path.strip())

            first = prepare()
            (first / "UAT.md").write_text("completed session")
            for name in (generator, template):
                (repo / name).write_text("uncommitted change")
            second = prepare()
            self.assertNotEqual(first, second)
            self.assertEqual((first / "UAT.md").read_text(), "completed session")
            for session in (first, second):
                self.assertEqual((session / "BUILD").read_text().strip(), revision)
                self.assertEqual((session / generator).read_bytes(), committed(generator))
            self.assertEqual((second / "UAT.md").read_bytes(), committed(template))


if __name__ == "__main__":
    unittest.main()
