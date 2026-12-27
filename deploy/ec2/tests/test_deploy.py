import importlib.util
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().parents[1] / "deploy.py"
SPEC = importlib.util.spec_from_file_location("flashcard_deploy", SCRIPT)
deploy = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(deploy)


class DeploymentTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name)
        (self.path / "settings.env").write_text(
            "AWS_REGION=us-west-2\n"
            "ECR_REPOSITORY=123456789012.dkr.ecr.us-west-2.amazonaws.com/flashcard\n"
            "PARAMETER_NAME=/flashcard/app-env\n"
            "SITE_PARAMETER_NAME=/flashcard/site-address\n",
            encoding="utf-8",
        )

    def test_fetches_current_site_and_deploys_without_exposing_runtime_secrets(self):
        calls = []

        def run(command, **kwargs):
            calls.append((command, kwargs))
            if command[:3] == ["aws", "ssm", "get-parameter"]:
                if "/flashcard/site-address" in command:
                    return subprocess.CompletedProcess(command, 0, "api.example.com\n", "")
                return subprocess.CompletedProcess(command, 0, "JWT_SECRET=test-secret\n", "")
            if command[:3] == ["aws", "ecr", "get-login-password"]:
                return subprocess.CompletedProcess(command, 0, "temporary-password\n", "")
            return subprocess.CompletedProcess(command, 0, "", "")

        with (
            patch.object(deploy, "DEPLOY_DIR", self.path),
            patch.object(deploy.os, "chdir"),
            patch.dict(deploy.os.environ, {}, clear=True),
            patch.object(deploy.subprocess, "run", side_effect=run),
        ):
            deploy.deploy("release-123")

        site_call = calls[0][0]
        secret_call = calls[1][0]
        self.assertIn("/flashcard/site-address", site_call)
        self.assertNotIn("--with-decryption", site_call)
        self.assertIn("/flashcard/app-env", secret_call)
        self.assertIn("--with-decryption", secret_call)
        compose_calls = [(command, options) for command, options in calls if command[:2] == ["docker", "compose"]]
        self.assertEqual([command[2] for command, _ in compose_calls], ["pull", "up"])
        self.assertEqual(compose_calls[-1][1]["env"]["SITE_ADDRESS"], "api.example.com")
        self.assertTrue(compose_calls[-1][1]["env"]["APP_IMAGE"].endswith(":release-123"))
        self.assertNotIn("JWT_SECRET", compose_calls[-1][1]["env"])
        self.assertEqual((self.path / "app.env").read_text(encoding="utf-8"), "JWT_SECRET=test-secret\n")
        self.assertEqual(stat.S_IMODE((self.path / "app.env").stat().st_mode), 0o600)
        self.assertFalse(os.path.exists(compose_calls[-1][1]["env"]["DOCKER_CONFIG"]))

    def test_invalid_hostname_stops_before_replacing_existing_settings(self):
        (self.path / "app.env").write_text("existing\n", encoding="utf-8")
        with (
            patch.object(deploy, "DEPLOY_DIR", self.path),
            patch.object(deploy.os, "chdir"),
            patch.object(deploy, "get_parameter", return_value="https://invalid.example.com"),
        ):
            with self.assertRaisesRegex(ValueError, "public DNS hostname"):
                deploy.deploy("release-123")
        self.assertEqual((self.path / "app.env").read_text(encoding="utf-8"), "existing\n")

    def test_invalid_tag_stops_before_aws_access(self):
        with patch.object(deploy, "get_parameter") as get_parameter:
            with self.assertRaisesRegex(ValueError, "Invalid image tag"):
                deploy.deploy("../invalid")
        get_parameter.assert_not_called()


if __name__ == "__main__":
    unittest.main()
