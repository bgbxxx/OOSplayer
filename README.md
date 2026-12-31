# OriginPlayer

[![Build OriginPlayer APK](https://github.com/bgbxxx/OOSplayer/actions/workflows/build.yml/badge.svg)](https://github.com/bgbxxx/OOSplayer/actions/workflows/build.yml)
[![Latest Release](https://img.shields.io/github/v/release/bgbxxx/OOSplayer?label=release)](https://github.com/bgbxxx/OOSplayer/releases/tag/latest)
[![Android 12+](https://img.shields.io/badge/Android-12%2B-3DDC84.svg)](#требования)
[![License: Unlicense](https://img.shields.io/badge/license-Unlicense-blue.svg)](LICENSE)

Компактная **Material Design 3 Expressive** медиа-шторка с живым аппаратным размытием, вдохновлённая китайским **Origin Player (原子随身听)** из OriginOS CN — сделана для глобальной OriginOS 6/7 (GL) и Android 12+ без root-прав.

## Возможности
* **Вызов свайпом от правого края экрана** с блокировкой системного жеста «Назад» внутри выбранной зоны (`systemGestureExclusionRects`, до 200 dp).
* **Живое GPU-размытие строго под карточкой** через `Window.setBackgroundBlurRadius()` на едином окне — блюр и карточка двигаются 1:1 при открытии, перетягивании и закрытии.
* **MD3E Pure View оверлей:** векторные иконки, `ExpressiveButtonGroup` (нажатая кнопка расширяется и мягко сжимает соседние), анимированный волнистый `WavySeekBarView` и переключение между активными плеерами в один тап.
* **Сквозная работа поверх приложений:** касания и свайпы вне карточки проходят прямо в приложение под ней и одновременно закрывают меню.
* **Гибкая настройка:** масштаб (`75–125%`) с живым предпросмотром границ, сила живого размытия (`0–40 dp`), размеры/отступ зоны свайпа с подсветкой, опциональный нейтральный индикатор у края, скрытие при открытой клавиатуре, опциональный горизонтальный режим и 3 режима цветов (**Обложка** / **Обои** / **Свои**).
* **Rolling-обновления:** встроенная проверка актуальной сборки через GitHub Releases API с переходом на прямую загрузку `.apk`.

## Скачать
Актуальная релизная сборка всегда доступна на странице релизов:
* [Скачать `OriginPlayer_latest.apk`](https://github.com/bgbxxx/OOSplayer/releases/download/latest/OriginPlayer_latest.apk)
* [Все файлы и список изменений (Releases)](https://github.com/bgbxxx/OOSplayer/releases/tag/latest)

## Требования и настройка (OriginOS / Android 12+)
1. Установите APK и откройте **OriginPlayer**.
2. Выдайте **Доступ к уведомлениям** (для перехвата активных медиа-сессий, обложек, перемотки и лайков).
3. Включите **Спец. возможности → OriginPlayer** *(если Android заблокировал тумблер как «Ограниченная настройка», откройте «О приложении → три точки → Разрешить ограниченные настройки»)*.
4. Добавьте приложение в исключения фонового энергосбережения (**Автозапуск** / **Без ограничений**).
5. Для живого GPU-размытия убедитесь, что в **Настройки → Для разработчиков** включён пункт **«Разрешить размытие на уровне окон»**.

## Разрешения и приватность
Приложение полностью открыто, не собирает телеметрию и запрашивает минимальный набор разрешений:
* `INTERNET` — только для проверки свежего релиза на `api.github.com/repos/bgbxxx/OOSplayer/releases/tags/latest`.
* `BIND_NOTIFICATION_LISTENER_SERVICE` — чтение активных `MediaSession` через `MediaSessionManager`.
* `BIND_ACCESSIBILITY_SERVICE` (`canTakeScreenshot="false"`) — отображение полоски жеста и панели плеера через `TYPE_ACCESSIBILITY_OVERLAY`, а также определение открытой клавиатуры (`TYPE_INPUT_METHOD`).

## Сборка и CI/CD
* Стек: **Kotlin**, **Pure View** (оверлей, 120 Гц без оверхеда Compose в фоне) + **Jetpack Compose MD3** (экран настроек).
* Формат версий: `1.0.<short_sha>#<workflow_run_number>` (`versionCode = run_number`).
* Подпись релизов в GitHub Actions использует приватные секреты репозитория:
  * `RELEASE_KEYSTORE_BASE64`
  * `RELEASE_STORE_PASSWORD`
  * `RELEASE_KEY_ALIAS`
  * `RELEASE_KEY_PASSWORD`

## Лицензия
Проект распространяется под лицензией [Unlicense](LICENSE) (общественное достояние).
