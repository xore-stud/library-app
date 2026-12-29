#!/usr/bin/env python3
"""Подготовить содержимое семи репозиториев и ZIP без отправки в GitHub.

python3 tools/package_repositories.py --organization xore-stud --output deployment/xore-stud
Назначение должно отсутствовать: чужие или ранее изменённые файлы не перезаписываются.
"""
import argparse
import json
from pathlib import Path
import shutil
import zipfile

from scaffold import create, REPOSITORIES, ROOT

APP_DIRECTORIES = ("app", "gradle", "tools", "tests", "templates", "docs", ".github")
APP_FILES = (".gitignore", "settings.gradle.kts", "build.gradle.kts", "gradle.properties",
             "gradlew", "gradlew.bat", "README.md", "TESTING.md")


def ignore_artifacts(directory, names):
    return [name for name in names if name in {
        "build", ".gradle", ".git", ".idea", "__pycache__", "local.properties", "deployment", "artifacts", ".env",
    } or name.endswith((".apk", ".aab", ".jks", ".keystore", ".pyc")) or name.startswith(".env.")]


def package(organization, output):
    # create проверяет имя организации и отказывается перезаписывать папку.
    create(organization, output)
    app = output / "library-app"
    for name in APP_DIRECTORIES:
        shutil.copytree(ROOT / name, app / name, ignore=ignore_artifacts)
    for name in APP_FILES:
        shutil.copy2(ROOT / name, app / name)
    registry = output / "library-registry"
    (registry / "tools").mkdir()
    shutil.copy2(ROOT / "tools/build_catalog.py", registry / "tools/build_catalog.py")
    workflows = registry / ".github/workflows"
    workflows.mkdir(parents=True)
    shutil.copy2(ROOT / "templates/registry-pages.yml", workflows / "catalog.yml")
    (registry / "README.md").write_text(f"""# Реестр библиотеки лекций

Источник меню и подключений для {organization}. Приложение читает опубликованный каталог:
https://{organization}.github.io/library-registry/version.json

## Первое включение

1. Сначала загрузить source.json и collections/ во все четыре lectures-* репозитория.
2. Затем загрузить файлы этого репозитория, включая .github/workflows/catalog.yml.
3. Settings → Actions: разрешить доверенный workflow. Settings → Pages → Source: GitHub Actions.
4. Actions → Publish catalog → Run workflow → дождаться успеха build и deploy.
5. Открыть адрес version.json выше и проверить, что это JSON, а не страница ошибки.

## Добавить лекцию

PDF загружается в нужный lectures-* репозиторий: collections/<набор>/lectures/lecture-0001.pdf.
Затем здесь вручную запустить Actions → Publish catalog → Run workflow.
Ни расписания, ни мгновенного межрепозиторного запуска пока нет.

## Источники и общие материалы

sources.json задаёт разрешённые публичные репозитории. Файлы directions/<направление>/direction.json
привязывают предмет к паре source_id и collection_id. Одинаковые названия не объединяют лекции.
Набор из common можно явно подключить нескольким предметам разных направлений.

Сборщик не исполняет код источников. Некорректные пути, PDF, номера или ссылки на отсутствующие
наборы прерывают публикацию. Предыдущий работающий Pages deployment сохраняется.
""", encoding="utf-8")
    updates = output / "library-updates"
    (updates / "updates").mkdir()
    (updates / "updates/stable.json").write_text(json.dumps({
        "schema_version": 1, "published": False,
        "notes": "Первый официальный APK ещё не опубликован. Канал обновлений настроен.",
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (updates / "README.md").write_text(f"""# Обновления Android-приложения

Официальный репозиторий выпусков: https://github.com/{organization}/library-updates
Манифест: updates/stable.json. Пока published=false: ссылки на несуществующий APK нет.

## Когда будет готов официальный выпуск

1. Ответственный собирает APK с постоянным приватным release-ключом.
2. Создаёт Release с тегом версии и прикладывает подписанный APK как asset.
3. После публикации проверяет скачивание APK по его настоящему адресу.
4. Обновляет stable.json: schema_version=1, published=true, version_code, version_name,
   min_android_api, apk_url, size_bytes, sha256, notes.
5. version_code должен быть больше прежнего; все APK для обновления подписываются одним ключом.

Не загружайте ключ подписи, пароль, токены или APK в Git-историю. APK размещается в Releases.
Редакторам PDF не нужен доступ к этому репозиторию на запись.
Debug APK из разработки не является официальным production-выпуском.
""", encoding="utf-8")
    for source_id, repository in REPOSITORIES.items():
        (output / repository / "README.md").write_text(f"""# {repository}

Публичный источник PDF для библиотеки {organization}. ID источника: `{source_id}`.
Права Write имеют только приглашённые редакторы; студентам аккаунт не нужен.

## Как добавить PDF

1. Открыть collections/<нужный-набор>/.
2. PDF поместить в lectures/ с именем lecture-0001.pdf, lecture-0002.pdf и т. д.
3. Если папки lectures/ ещё нет, при загрузке через git создать её вместе с первым файлом.
   Через сайт GitHub сначала можно создать путь lectures/lecture-0001.pdf через загрузку папки
   либо воспользоваться GitHub Desktop, сохранив указанную структуру.
4. Необязательные темы добавить в lecture_titles файла collection.json, например {{"1":"Введение"}}.
5. Сохранить изменения. Затем в library-registry запустить Publish catalog → Run workflow.

Только PDF до 100 МиБ, номера 1–9999. Имена папок — латиница нижнего регистра и дефис.
Через сайт GitHub загружайте файлы до 25 МиБ; более крупные — через Git/GitHub Desktop.
Не добавляйте .gitkeep, архивы, скрипты и произвольные файлы: строгая проверка их отклонит.
Пустой набор обозначается collection.json, пустые папки в Git не сохраняются.

source.json должен сохранять ID `{source_id}`. Общие наборы размещаются в lectures-common
и подключаются к предметам через реестр; совпадение названий автоматически их не объединяет.
Добавляйте только материалы, которые вправе распространять публично.
""", encoding="utf-8")
    archives = output / "archives"
    archives.mkdir()
    repositories = ("library-app", "library-updates", "library-registry", *REPOSITORIES.values())
    for name in repositories:
        with zipfile.ZipFile(archives / f"{name}.zip", "w", zipfile.ZIP_DEFLATED) as archive:
            for path in sorted((output / name).rglob("*")):
                if path.is_file():
                    archive.write(path, path.relative_to(output / name))
    return list(repositories)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--organization", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    names = package(args.organization, args.output)
    print(f"Подготовлено {len(names)} репозиториев и ZIP в {args.output}. Ничего не отправлялось в GitHub.")
