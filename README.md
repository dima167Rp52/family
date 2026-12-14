# Family

Android-приложение для семейных напоминаний и общения.

## Реализовано

- Выбор роли: родитель или ребёнок.
- Google-вход через Firebase Authentication и Credential Manager.
- Создание семьи и вступление по коду.
- Отдельные коды приглашения для родителей и детей.
- Список участников семьи.
- Общий чат.
- Общие напоминания и этапы «Ожидает» → «В процессе» → «Готово».
- Локальное планирование уведомлений для участника, которому назначена задача.
- Firestore-кэш для доступных офлайн данных.

## Настройка Firebase (один раз)

1. Создай проект в [Firebase Console](https://console.firebase.google.com/).
2. Добавь Android-приложение с package name `com.dima.family`.
3. Включи Authentication → Sign-in method → Google.
4. Создай базу Cloud Firestore.
5. Добавь SHA-1 debug-сертификата Android-приложения (задача Gradle `signingReport`).
6. Скачай `google-services.json` и положи его в `app/google-services.json`.
7. Опубликуй правила из файла `firestore.rules` в разделе Firestore → Rules.

Файл `google-services.json` не хранится в GitHub: он должен быть создан для твоего Firebase-проекта.

## Проверка сборки

GitHub Actions запускает сборку и для pull request в `main`.

## Сборка

GitHub Actions собирает debug APK после push в `main`. Скачай artifact `family-debug-apk` из последнего запуска Actions.

Firestore на Android поддерживает локальный кэш: уже загруженные данные доступны без сети, а локальные записи синхронизируются при восстановлении соединения. Для доставки новых сообщений и напоминаний на другой телефон ему потребуется снова подключиться к интернету.
