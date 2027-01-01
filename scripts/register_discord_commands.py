#!/usr/bin/env python3
"""Register the Discord app's user-installable slash commands."""

import json
import os
import re
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

LANGUAGES = (
    ("English", "en"),
    ("Russian", "ru"),
    ("Spanish", "es"),
    ("French", "fr"),
    ("German", "de"),
    ("Ukrainian", "ua"),
)


def string_option(name, description, *, required, max_length):
    return {
        "type": 3, "name": name, "description": description,
        "required": required, "min_length": 1, "max_length": max_length,
    }


COMMANDS = [
    {
        "name": "link", "description": "Link your Flashcard account",
        "options": [string_option("code", "The code from Flashcard", required=False, max_length=32)],
    },
    {"name": "unlink", "description": "Disconnect your Flashcard account"},
    {
        "name": "lookup", "description": "Look up a word and save it to a Flashcard deck",
        "options": [
            string_option("word", "A word or short phrase", required=True, max_length=1024),
            string_option("context", "A sentence showing how the word is used", required=False, max_length=1000),
            {
                **string_option("word-language", "Language of the word (default: detect automatically)",
                                required=False, max_length=2),
                "choices": [{"name": name, "value": code} for name, code in LANGUAGES],
            },
            {
                **string_option("response-language", "Language for the definition (default: language of the word)",
                                required=False, max_length=13),
                "choices": [{"name": "Language of the word", "value": "word_language"}]
                + [{"name": name, "value": code} for name, code in LANGUAGES],
            },
            {
                **string_option("translate-into", "Choose one language or open the multiple-language menu",
                                required=False, max_length=8),
                "choices": [{"name": name, "value": code} for name, code in LANGUAGES]
                + [{"name": "Multiple languages", "value": "multiple"}],
            },
        ],
    },
]


def main():
    app_id = os.environ.get("DISCORD_APPLICATION_ID", "")
    token = os.environ.get("DISCORD_BOT_TOKEN")
    if not re.fullmatch(r"[0-9]{1,20}", app_id) or not token:
        raise SystemExit("Set DISCORD_APPLICATION_ID and DISCORD_BOT_TOKEN.")

    for command in COMMANDS:
        payload = {"type": 1, "integration_types": [1], "contexts": [0, 1, 2], **command}
        request = Request(
            f"https://discord.com/api/v10/applications/{app_id}/commands",
            method="POST",
            data=json.dumps(payload).encode(),
            headers={"Authorization": f"Bot {token}", "Content-Type": "application/json",
                     "User-Agent": "FlashcardBackendDiscord/1.0"},
        )
        try:
            with urlopen(request, timeout=10) as response:
                response.read()
        except HTTPError as error:
            raise SystemExit(f"Discord rejected /{command['name']} with HTTP {error.code}.") from None
        except (URLError, TimeoutError):
            raise SystemExit(f"Could not reach Discord while registering /{command['name']}.") from None
        print(f"Registered /{command['name']}")


if __name__ == "__main__":
    main()
