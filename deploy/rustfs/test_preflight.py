"""真实 docker compose config 边界测试。仅复制模板和 Compose 清单，不读取站点 .env。"""
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


class PreflightTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.keys = root / "keys"
        source = Path(__file__).resolve().parents[3]
        storage = Path("GameEvalSys-Backend/deploy/rustfs")
        backend = Path("GameEvalSys-Backend/deploy/docker-single")
        frontend = Path("GameEvalSys-Frontend/deploy/manual")
        for directory in (storage, backend, frontend):
            (root / directory).mkdir(parents=True)
            for manifest in (source / directory).glob("*.yml"):
                shutil.copyfile(manifest, root / directory / manifest.name)
        self.script = root / storage / "preflight.py"
        shutil.copyfile(source / storage / "preflight.py", self.script)
        self.env = {"PATH": os.environ["PATH"], "HOME": str(root), "STORE_DIR": str(self.keys)}
        subprocess.run([source / storage / "generate-env.sh", self.keys], env=self.env, check=True)
        self.jwt, self.receipt, self.password = (secrets.token_hex(24) for _ in range(3))
        self.bff = root / frontend / ".env"
        self.api = root / backend / ".env"
        self.source = source
        self.db = self.keys / "migration-db.env"
        for template, dest in ((backend / ".env.example", self.api),
                               (frontend / ".env.template", self.bff)):
            text = (source / template).read_text()
            lines = text.splitlines()
            for key, value in (("JWT_SECRET", self.jwt), ("FILE_RECEIPT_SECRET", self.receipt)):
                indices = [i for i, line in enumerate(lines) if line.startswith(key + "=")]
                self.assertEqual(len(indices), 1, key)
                lines[indices[0]] = key + "=" + value
            dest.write_text("\n".join(lines) + "\n")
        self.db.write_text("MIGRATION_DB_URL=jdbc:mariadb://mariadb:3306/gameeval\n"
                           f"MIGRATION_DB_USER=readonly\nMIGRATION_DB_PASSWORD={self.password}\n")

    def probe(self, expected, marker):
        result = subprocess.run([sys.executable, self.script], env=self.env, text=True,
                                capture_output=True, timeout=40, check=False)
        output = result.stdout + result.stderr
        for value in (self.jwt, self.receipt, self.password):
            self.assertFalse(value in output, "预检泄露凭据")
        self.assertEqual(result.returncode, expected)
        self.assertTrue(marker in output)

    def test_receipt_template(self):
        for key in ("FILE_RECEIPT_TTL_SECONDS", "FILE_RECEIPT_ISSUER", "FILE_RECEIPT_AUDIENCE"):
            self.assertTrue(any(line.startswith(key + "=") for line in self.bff.read_text().splitlines()), key)

    def test_reject_repository_examples_even_when_both_sides_match(self):
        api, bff = self.api.read_text(), self.bff.read_text()
        for example in ("GameEvalSys-Backend/deploy/docker-single/.env.example",
                        "GameEvalSys-Frontend/upload-bff/.env.example"):
            with self.subTest(example=example):
                sample = next(line.split("=", 1)[1] for line in (self.source / example).read_text().splitlines()
                              if line.startswith("FILE_RECEIPT_SECRET="))
                self.api.write_text(api.replace(self.receipt, sample))
                self.bff.write_text(bff.replace(self.receipt, sample))
                self.probe(1, "FILE_RECEIPT_SECRET")

    def test_valid_configuration(self):
        self.probe(0, "配置预检通过")

    def test_reject_missing_file_and_inconsistent_signing(self):
        text = self.bff.read_text()
        self.bff.write_text(text.replace(self.receipt, ""))
        self.probe(1, "FILE_RECEIPT_SECRET")
        self.bff.write_text(text.replace(self.jwt, self.receipt))
        self.probe(1, "JWT_SECRET")
        self.bff.unlink()
        self.probe(2, "manual/.env")

    def test_reject_wrong_database_and_account(self):
        text = self.db.read_text()
        self.db.write_text(text.replace("/gameeval", "/another"))
        self.probe(1, "MIGRATION_DB_URL")
        self.db.write_text(text.replace("readonly", "root"))
        self.probe(1, "只读账号")

    def test_reject_conflicting_storage_settings(self):
        writer = self.keys / "writer.env"
        writer.write_text(writer.read_text().replace("gameeval-submissions", "another-bucket"))
        self.probe(1, "SUBMISSION_S3_BUCKET")
        shutil.copyfile(self.keys / "reader.env", writer)
        self.probe(1, "WRITER")
        self.env["COMPOSE_PROJECT_NAME"] = "other"
        self.probe(1, "网络名")


if __name__ == "__main__":
    unittest.main()
