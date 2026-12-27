#!/usr/bin/env python3
"""Deploy a tagged image using the instance's AWS role and SSM settings."""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile


DEPLOY_DIR = Path("/opt/flashcard")
IMAGE_TAG = re.compile(r"[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}\Z")
HOSTNAME = re.compile(r"(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}\Z")


def read_settings(path):
    """Read non-secret, simple KEY=value settings written during bootstrap."""
    settings = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        key, separator, value = line.partition("=")
        if not separator or not key or not value:
            raise ValueError("Invalid entry in settings.env")
        settings[key] = value
    return settings


def get_parameter(name, region, decrypt=False):
    command = [
        "aws", "ssm", "get-parameter", "--region", region,
        "--name", name, "--query", "Parameter.Value", "--output", "text",
        "--no-cli-pager",
    ]
    if decrypt:
        command.append("--with-decryption")
    result = subprocess.run(command, check=True, capture_output=True, text=True)
    if not result.stdout.strip():
        raise ValueError(f"SSM parameter {name} is empty")
    return result.stdout


def write_runtime_settings(contents):
    """Replace the root-only Compose env file without exposing partial writes."""
    temp_path = None
    try:
        with tempfile.NamedTemporaryFile(
            mode="w", encoding="utf-8", dir=DEPLOY_DIR, prefix="app.env.", delete=False
        ) as temp_file:
            temp_path = Path(temp_file.name)
            temp_file.write(contents)
        temp_path.replace(DEPLOY_DIR / "app.env")
    finally:
        if temp_path is not None:
            temp_path.unlink(missing_ok=True)


def deploy(tag):
    if not IMAGE_TAG.fullmatch(tag):
        raise ValueError("Invalid image tag")

    os.chdir(DEPLOY_DIR)
    settings = read_settings(DEPLOY_DIR / "settings.env")
    region = settings["AWS_REGION"]
    hostname = get_parameter(settings["SITE_PARAMETER_NAME"], region).strip()
    if not HOSTNAME.fullmatch(hostname):
        raise ValueError("The site-address parameter must contain a public DNS hostname")
    runtime_settings = get_parameter(settings["PARAMETER_NAME"], region, decrypt=True)

    repository = settings["ECR_REPOSITORY"]
    image = f"{repository}:{tag}"
    environment = os.environ.copy()
    environment.update(settings)
    environment.update(APP_IMAGE=image, SITE_ADDRESS=hostname)

    # Keep ECR's short-lived Docker login in a private temporary directory.
    with tempfile.TemporaryDirectory(prefix="flashcard-docker-") as docker_config:
        environment["DOCKER_CONFIG"] = docker_config
        password = subprocess.run(
            ["aws", "ecr", "get-login-password", "--region", region],
            check=True, capture_output=True, text=True,
        ).stdout
        subprocess.run(
            ["docker", "login", "--username", "AWS", "--password-stdin", repository.split("/")[0]],
            input=password, check=True, text=True, env=environment,
        )
        write_runtime_settings(runtime_settings)
        subprocess.run(["docker", "compose", "pull"], check=True, env=environment)
        subprocess.run(["docker", "compose", "up", "-d", "--remove-orphans"], check=True, env=environment)

    print(f"Started {image} for https://{hostname}.")


def main():
    parser = argparse.ArgumentParser(description="Deploy an image already pushed to ECR.")
    parser.add_argument("image_tag", help="Immutable ECR image tag to deploy")
    args = parser.parse_args()
    try:
        deploy(args.image_tag)
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError) as error:
        print(f"Deployment failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
