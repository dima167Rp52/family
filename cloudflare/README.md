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

## Подключение Android

На экране Family укажи HTTPS-адрес Worker без `/health`. Создай отдельный логин и пароль Family.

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

Пароли хешируются PBKDF2-HMAC-SHA256 с уникальной случайной солью и отдельным секретом PASSWORD_PEPPER. Секрет хранится в Cloudflare, а не в GitHub или базе. В базе сохраняется хеш токена сессии, а не сам токен. Приложение должно обращаться к серверу по HTTPS.

## Бесплатные лимиты

По текущей документации Workers Free ограничен 100 000 HTTP-запросов в сутки и 10 мс CPU на запрос. D1 Free включает 5 млн прочитанных строк и 100 000 записанных строк в сутки. После превышения дневных лимитов запросы D1 могут возвращать ошибку до сброса лимитов в полночь UTC. Для небольшого семейного тестирования этого может хватить, но частую синхронизацию лучше не включать.

Официальные сведения: [Workers limits](https://developers.cloudflare.com/workers/platform/limits/) и [D1 pricing](https://developers.cloudflare.com/d1/platform/pricing/).

## Важно об офлайне

Напоминания, уже загруженные и сохранённые на телефоне, могут срабатывать без интернета. Новые задачи, чат и синхронизация между участниками требуют интернета. Сейчас сервер хранит данные в новой облачной базе; данные из старой локальной SQLite автоматически не переносятся.