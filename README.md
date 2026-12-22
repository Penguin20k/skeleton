# DEX Skeleton

Один файл `.plugin`: Python-загрузчик и вшитый `DEX_BASE64`.

## Структура
- `loader/plugin.py`: загрузка DEX и обновление из GitHub Releases
- `loader/build.py`: вшивает `classes.dex` в плагин
- `src/main/java/com/example/skeleton/Main.java`: ваш код
- `.github/workflows/build.yml`: сборка и релиз по тегу

## Сборка (нужны JDK 17 и Android SDK)
    ./gradlew buildDex
    python3 loader/build.py
Результат: `build/plugin/skeleton.plugin`.

## Выпуск новой версии
1. Поднять `__version__` в `loader/plugin.py`, например `1.0.1`.
2. Закоммитить и запушить тег `v1.0.1`.

## Как работает обновление
Берётся самый новый релиз (не draft и не prerelease) с файлом `skeleton.plugin`,
версия которого строго выше установленной. Перед заменой проверяются синтаксис,
`__id__`, `__version__` и наличие `DEX_BASE64`. Отката и выбора версии нет.

## Перед использованием
Поменяйте `__id__`, `__name__`, `GITHUB_REPO` в `loader/plugin.py`.
Лицензия исходного проекта сохранена в `LICENSE`.
