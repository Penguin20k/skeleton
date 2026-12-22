import base64
import os
import re
import threading

import requests
from android_utils import log
from base_plugin import BasePlugin
from client_utils import get_last_fragment
from dalvik.system import InMemoryDexClassLoader
from java import dynamic_proxy
from java.lang import Runnable
from java.nio import ByteBuffer
from org.telegram.messenger import AndroidUtilities, ApplicationLoader, LocaleController
from ui.alert import AlertDialogBuilder
from ui.bulletin import BulletinHelper
from ui.settings import Text

__id__ = "dex_skeleton"
__name__ = "Herogramm"
__description__ = "Фильтр спама, переименование и очистка файлов перед отправкой."
__author__ = "based on re:extera (@bleizixPlugins, @fossSquad, @migor1103, @xssmash)"
__version__ = "1.3.0"
__icon__ = "ReexteraXssmash/1"
__min_version__ = "12.8.1"

# Настройки каркаса
GITHUB_REPO = "Penguin20k/skeleton"
ASSET_NAME = "skeleton.plugin"
MAIN_CLASS = "com.example.skeleton.Main"

# Подставляется скриптом loader/build.py
DEX_BASE64 = ""

API_URL = f"https://api.github.com/repos/{GITHUB_REPO}/releases?per_page=30"
HEADERS = {"User-Agent": "dex-skeleton-updater", "Accept": "application/vnd.github+json"}

STRINGS = {
    "check":     ("Проверить обновления", "Check for updates"),
    "auto":      ("Проверять при запуске", "Check on startup"),
    "checking":  ("Проверяю обновления...", "Checking for updates..."),
    "latest":    ("Установлена последняя версия", "You have the latest version"),
    "available": ("Доступна версия", "Version available:"),
    "update":    ("Обновить", "Update"),
    "later":     ("Позже", "Later"),
    "loading":   ("Загрузка...", "Downloading..."),
    "done":      ("Обновлено. Перезапустите приложение.", "Updated. Restart the app."),
    "failed":    ("Ошибка обновления", "Update failed"),
}


def tr(key):
    lang = LocaleController.getInstance().getCurrentLocale().getLanguage()
    return STRINGS[key][0 if lang in ("ru", "uk", "be") else 1]


def parse_version(text):
    """'v1.4.2-ghost' -> (1, 4, 2, 0). Возвращает None, если это не версия."""
    match = re.match(r"\s*v?(\d+(?:\.\d+){0,3})", str(text))
    if not match:
        return None
    parts = [int(p) for p in match.group(1).split(".")]
    return tuple(parts + [0] * (4 - len(parts)))


def read_meta(source, name):
    match = re.search(rf"^{name}\s*=\s*[\"']([^\"']*)[\"']", source, re.MULTILINE)
    return match.group(1) if match else None


class UIRunnable(dynamic_proxy(Runnable)):
    def __init__(self, func):
        super().__init__()
        self.func = func

    def run(self):
        self.func()


def on_ui(func):
    AndroidUtilities.runOnUIThread(UIRunnable(func))


def notify(message):
    on_ui(lambda: BulletinHelper.show_info(message, get_last_fragment()))


class Updater:
    def __init__(self):
        self.installed = __version__
        self._busy = threading.Lock()

    def find_newer(self):
        """Самый новый релиз строго выше установленной версии или None."""
        response = requests.get(API_URL, headers=HEADERS, timeout=10)
        response.raise_for_status()

        best, best_version = None, parse_version(self.installed)
        for release in response.json():
            if release.get("draft") or release.get("prerelease"):
                continue
            tag = release.get("tag_name", "")
            version = parse_version(tag)
            if version is None or version <= best_version:
                continue
            url = next((a.get("browser_download_url") for a in release.get("assets", [])
                        if a.get("name") == ASSET_NAME), None)
            if url:
                best = {"tag": tag, "url": url, "notes": (release.get("body") or "").strip()}
                best_version = version
        return best

    def check(self, manual):
        def work():
            if not self._busy.acquire(blocking=False):
                return
            try:
                release = self.find_newer()
                if release:
                    on_ui(lambda: self.ask(release))
                elif manual:
                    notify(tr("latest"))
            except Exception as e:
                log(f"[{__id__}] check failed: {e}")
                if manual:
                    notify(f"{tr('failed')}: {e}")
            finally:
                self._busy.release()

        threading.Thread(target=work, daemon=True).start()

    def ask(self, release):
        fragment = get_last_fragment()
        if fragment is None or fragment.getParentActivity() is None:
            return

        def accept(dialog, *args):
            dialog.dismiss()
            notify(tr("loading"))
            threading.Thread(target=self.install, args=(release,), daemon=True).start()

        builder = AlertDialogBuilder(fragment.getParentActivity())
        builder.set_title(f"{tr('available')} {release['tag']}")
        builder.set_message(release["notes"][:1500] or f"{self.installed} → {release['tag']}")
        builder.set_positive_button(tr("update"), accept)
        builder.set_negative_button(tr("later"), lambda dialog, *args: dialog.dismiss())
        builder.show()

    def install(self, release):
        if not self._busy.acquire(blocking=False):
            return
        try:
            response = requests.get(release["url"], headers=HEADERS, timeout=60)
            response.raise_for_status()
            data = response.content
            source = data.decode("utf-8")

            # Проверяем файл до того, как заменить текущий плагин
            compile(source, ASSET_NAME, "exec")
            if read_meta(source, "__id__") != __id__:
                raise ValueError("чужой плагин / wrong plugin id")
            new_version = read_meta(source, "__version__")
            parsed = parse_version(new_version)
            if parsed is None or parsed <= parse_version(self.installed):
                raise ValueError(f"версия не новее / not newer: {new_version}")
            if not read_meta(source, "DEX_BASE64"):
                raise ValueError("нет DEX_BASE64 / no DEX inside")

            path = __file__[:-1] if __file__.endswith(".pyc") else __file__
            temp = path + ".tmp"
            with open(temp, "wb") as f:
                f.write(data)
            os.replace(temp, path)

            self.installed = new_version
            notify(tr("done"))
        except Exception as e:
            log(f"[{__id__}] install failed: {e}")
            notify(f"{tr('failed')}: {e}")
        finally:
            self._busy.release()


class Plugin(BasePlugin):
    def on_plugin_load(self):
        self.updater = Updater()
        self.dex_main = None
        try:
            self.load_dex()
        except Exception as e:
            # Обновление должно работать, даже если DEX сломан
            log(f"[{__id__}] dex load failed: {e}")
            notify(f"DEX: {e}")
        if self.auto_check_enabled():
            self.updater.check(manual=False)

    def auto_check_enabled(self):
        if self.dex_main is None:
            return True
        try:
            return bool(self.dex_main.getMethod("isAutoCheck").invoke(None))
        except Exception as e:
            log(f"[{__id__}] auto check flag: {e}")
            return True

    def load_dex(self):
        if not DEX_BASE64:
            raise ValueError("DEX_BASE64 is empty, run loader/build.py")
        buffer = ByteBuffer.wrap(base64.b64decode(DEX_BASE64))
        loader = InMemoryDexClassLoader(buffer, ApplicationLoader.applicationContext.getClassLoader())
        self.dex_main = loader.loadClass(MAIN_CLASS)
        self.dex_main.getMethod("initAndStart").invoke(None)
        set_host = next(m for m in self.dex_main.getMethods() if m.getName() == "setHost")
        set_host.invoke(None, UIRunnable(self.check_now), __version__)

    def on_plugin_unload(self):
        if self.dex_main is None:
            return
        try:
            self.dex_main.getMethod("onUnload").invoke(None)
        except Exception as e:
            log(f"[{__id__}] unload failed: {e}")
        self.dex_main = None

    def create_settings(self):
        items = [Text(text="Открыть меню Herogramm", icon="msg_settings",
                      on_click=lambda v: self.open_settings())]
        if self.dex_main is None:
            # Если DEX не загрузился, меню нет, а обновиться всё равно нужно
            items.append(Text(text=tr("check"), icon="msg_retry",
                              on_click=lambda v: self.check_now()))
        return items

    def open_settings(self):
        if self.dex_main is None:
            notify("DEX не загружен")
            return
        try:
            self.dex_main.getMethod("showSettings").invoke(None)
        except Exception as e:
            log(f"[{__id__}] settings failed: {e}")
            notify(str(e))

    def check_now(self):
        notify(tr("checking"))
        self.updater.check(manual=True)
