# Family Cloudflare API

Облачный сервер Family на Cloudflare Workers + D1. Он не зависит от домашнего компьютера: Worker выполняется при запросах, а D1 постоянно хранит аккаунты, семьи, приглашения, напоминания и сообщения.

## Что понадобится

- Аккаунт Cloudflare с доступом к Workers и D1.
- Node.js 20 или новее (рекомендуется актуальная LTS-версия).
- Терминал и интернет.

Cloudflare обновил возрастное условие для сервисов до 16 лет с учётом местных законов. Если аккаунт нельзя создавать самостоятельно по возрасту или местным правилам, попроси родителя/опекуна выполнить настройку от своего имени. Не обходи возрастные ограничения.

## Установка и публикация

Открой терминал в папке `cloudflare`:

1. Войди в Cloudflare:

   `npx wrangler@latest login`

2. Создай облачную базу:

   `npx wrangler@latest d1 create family-db`

   Скопируй `database_id` из ответа.

3. Открой `wrangler.toml` и замени `PASTE_DATABASE_ID_HERE` на настоящий ID, сохранив кавычки.

4. Создай секрет для защиты паролей. Сгенерируй длинную случайную строку командой:

   `node -e "console.log(require('crypto').randomBytes(32).toString('hex'))"`

   Затем выполни:

   `npx wrangler@latest secret put PASSWORD_PEPPER`

   Вставь сгенерированную строку в запрос Wrangler. **Не публикуй её, не добавляй в GitHub и не отправляй в чат.**

5. Создай таблицы в удалённой базе:

   `npx wrangler@latest d1 migrations apply family-db --remote`

6. Опубликуй сервер:

   `npx wrangler@latest deploy`

Wrangler покажет HTTPS-адрес примерно такого вида:

`https://family-api.<твой-субдомен>.workers.dev`

Проверка:

`https://family-api.<твой-субдомен>.workers.dev/health`

Должен вернуться JSON с `"ok": true`.

## Обновление уже работающего сервера

Если Worker и база `family-db` уже используются, **не создавай новую базу**. Сохрани прежний `database_id` в `wrangler.toml`, затем выполни из папки `cloudflare`:

`npx wrangler@latest d1 migrations apply family-db --remote`

`npx wrangler@latest deploy`

Миграция `0005_repeating_reminders.sql` добавляет дни повтора, часовой пояс и дату следующего запуска. Существующие разовые напоминания получают значение `repeat_days = 0` и продолжают работать как раньше.

## Подключение Android

На экране Family укажи HTTPS-адрес Worker без `/health`. Создай отдельный логин и пароль Family.

## Фото, файлы и push-уведомления

Отправка фото и файлов работает через Cloudflare D1 — дополнительное хранилище R2 не требуется. Файл до 10 МБ делится на части по 1 МБ и сохраняется в D1. У каждого файла есть проверка членства в семье; скачать вложение может только вошедший участник этой семьи.

Для D1 Free действуют ограничения бесплатного тарифа Cloudflare: до 500 МБ на одну базу и лимит 2 000 000 байт на строку/BLOB. Поэтому файл сохраняется частями, а общее место для вложений ограничено свободным пространством базы. Не загружай личные документы, которые не должны храниться в облаке.

### Push-уведомления родителю

Firebase Cloud Messaging (FCM) бесплатен и доступен на тарифе Firebase Spark без платёжных данных.

1. В Firebase Console создай проект и добавь Android-приложение с package name `com.dima.family`.
2. Скачай `google-services.json` и сохрани его локально в `app/google-services.json`.
3. Для сборки через GitHub Actions добавь секрет репозитория `GOOGLE_SERVICES_JSON_BASE64`. В PowerShell из корня проекта выполни:

   `[Convert]::ToBase64String([IO.File]::ReadAllBytes("app\google-services.json")) | Set-Clipboard`

   В GitHub открой Settings → Secrets and variables → Actions → New repository secret. Имя: `GOOGLE_SERVICES_JSON_BASE64`, значение — скопированная строка. Сам файл не нужно публиковать в репозитории.
4. В Firebase Console → Project settings → Service accounts создай приватный ключ сервисного аккаунта. Не отправляй этот JSON в чат и не добавляй его в GitHub.
5. В папке `cloudflare` выполни:

   `npx wrangler@latest secret put FCM_SERVICE_ACCOUNT_JSON`

   Вставь в терминал содержимое JSON-файла сервисного аккаунта. Секрет сохранится в Cloudflare.
6. Опубликуй Worker ещё раз:

   `npx wrangler@latest deploy`

После этого установи свежий APK на телефоны родителя и ребёнка. При первом запуске разреши уведомления Android. Push отправляется родителю при новом сообщении в семейном чате и когда ребёнок нажимает «Сделаю».

Без Firebase-конфигурации сборка APK всё равно проходит, но удалённые push-уведомления не включаются. Уведомления о времени напоминания на телефоне ребёнка работают отдельно, через Android AlarmManager.

## API

- `POST /api/auth/register`
- `POST /api/auth/login`
- `POST /api/auth/logout`
- `GET /api/me`
- `POST /api/families`
- `POST /api/families/join`
- `POST /api/families/invites`
- `GET /api/families/me`
- `GET/POST /api/reminders`
- `PATCH /api/reminders/{id}`
- `GET/POST /api/messages`
- `PATCH/DELETE /api/messages/{id}` — изменить или удалить своё сообщение.
- Разовые напоминания со статусом «Готово» автоматически удаляются через 5 часов; еженедельные напоминания сохраняются и возвращаются в статус «Ожидает» при следующем выбранном дне. Worker проверяет расписание каждые 5 минут.

Пароли хешируются PBKDF2-HMAC-SHA256 с уникальной случайной солью и отдельным секретом PASSWORD_PEPPER. Секрет хранится в Cloudflare, а не в GitHub или базе. В базе сохраняется хеш токена сессии, а не сам токен. Приложение должно обращаться к серверу по HTTPS.

## Бесплатные лимиты

По текущей документации Workers Free ограничен 100 000 HTTP-запросов в сутки и 10 мс CPU на запрос. D1 Free включает 5 млн прочитанных строк и 100 000 записанных строк в сутки. После превышения дневных лимитов запросы D1 могут возвращать ошибку до сброса лимитов в полночь UTC. Для небольшого семейного тестирования этого может хватить, но частую синхронизацию лучше не включать.

Официальные сведения: [Workers limits](https://developers.cloudflare.com/workers/platform/limits/) и [D1 pricing](https://developers.cloudflare.com/d1/platform/pricing/).

## Важно об офлайне

Напоминания, уже загруженные и сохранённые на телефоне, могут срабатывать без интернета. Новые задачи, чат и синхронизация между участниками требуют интернета. Сейчас сервер хранит данные в новой облачной базе; данные из старой локальной SQLite автоматически не переносятся.