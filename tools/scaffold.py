#!/usr/bin/env python3
"""Создать локальные заготовки семи репозиториев, ничего не отправляя в GitHub.

Пример: python3 tools/scaffold.py --organization YOUR-ORG --output build/repos
Существующая папка назначения НЕ перезаписывается.
"""
import argparse
import json
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
REPOSITORIES = {"chem": "lectures-chem", "bio": "lectures-bio", "mahp": "lectures-mahp", "common": "lectures-common"}


def write_json(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def create(organization, output):
    if not re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?", organization):
        raise ValueError("Нужно корректное имя GitHub-организации")
    output.mkdir(parents=True, exist_ok=False)
    demo = json.loads((ROOT / "app/src/main/assets/demo-catalog.json").read_text(encoding="utf-8"))
    registry = output / "library-registry"
    write_json(registry / "sources.json", {"schema_version": 1, "sources": [
        {"id": key, "repository": f"{organization}/{repo}", "branch": "main", "enabled": True}
        for key, repo in REPOSITORIES.items()
    ]})
    for direction in demo["directions"]:
        write_json(registry / "directions" / direction["id"] / "direction.json", {"schema_version": 1, **direction})
    for key, repo in REPOSITORIES.items():
        write_json(output / repo / "source.json", {"schema_version": 1, "id": key, "title": f"Материалы {repo}"})
    for collection in demo["collections"]:
        write_json(output / REPOSITORIES[collection["source_id"]] / "collections" / collection["id"] / "collection.json", {
            "schema_version": 1, "id": collection["id"], "title": collection["title"], "lecture_titles": {},
        })
    (output / "library-app").mkdir()
    (output / "library-updates").mkdir()
    for folder in output.iterdir():
        (folder / "README.md").write_text(f"# {folder.name}\n\nЛокальная заготовка. См. инструкцию основного Android-проекта.\n", encoding="utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--organization", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    create(args.organization, args.output)
    print(f"Создано: {args.output}. Данные никуда не отправлялись.")
