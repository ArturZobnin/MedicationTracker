# MedicationTracker API

Локальный backend на FastAPI и PostgreSQL. API хранит аккаунты, сессии, связи с Google и Яндекс ID, профили и их синхронизированные данные о лекарствах.

## Запуск через Docker Compose

Создайте файл `.env` в папке `backend`. Для локальной разработки подставьте уникальный пароль, состоящий из букв и цифр, в обе строки.

```dotenv
POSTGRES_PASSWORD=replace_with_local_password
DATABASE_URL=postgresql+psycopg://tracker:replace_with_local_password@db:5432/tracker
```

Из папки `backend` выполните `docker compose up --build -d --wait`. Сначала запустится PostgreSQL, затем Alembic применит миграции и запустится API. API доступен на `http://127.0.0.1:8080`, OpenAPI в `/docs`, проверка готовности в `/health/ready`. Порт PostgreSQL остаётся внутри сети Compose. Данные хранятся в именованном томе `postgres_data`. Команда `docker compose stop` останавливает сервисы и сохраняет данные.

На VPS этот же стек запускается через Docker Compose. Для внешнего доступа настройте HTTPS-прокси на хосте, который будет направлять запросы на `127.0.0.1:8080`. По умолчанию API запускается с `TRACKER_ENV=production`.

Для локальной проверки команда `docker compose exec -e TRACKER_ENV=development api python -m tracker_api.dev_account` создаёт тестовый аккаунт и выводит токен сроком на один час. Передайте его как `Authorization: Bearer <token>` в OpenAPI или HTTP-клиенте. Для проверки изоляции создайте два аккаунта и профили от их имени. Токен следует хранить локально, как пароль.

## Запуск с локальным PostgreSQL

Из папки `backend` установите зависимости командой `python -m pip install -r requirements.txt` в виртуальном окружении. Задайте `DATABASE_URL` для выделенной локальной базы, затем выполните `python -m alembic upgrade head` и `python -m uvicorn tracker_api.main:create_app --factory --host 127.0.0.1 --port 8080`. Для создания тестового аккаунта задайте `TRACKER_ENV=development` и выполните `python -m tracker_api.dev_account` в другом терминале с той же строкой подключения.

## Тестовый запуск на Render и Neon

1. Создайте отдельный проект Neon на плане Free. Выберите регион Frankfurt, если он доступен, чтобы база находилась рядом с API. Через **Connect** скопируйте прямую строку соединения с отключённым **Connection pooling**. Оставьте параметры TLS из строки Neon.
2. После публикации ветки с `render.yaml` и `backend/` создайте в Render **New → Blueprint** и выберите эту ветку репозитория. Вставьте строку Neon в переменную `DATABASE_URL` в Render. Она содержит пароль и должна храниться в настройках сервиса. Blueprint создаёт один Free Web Service. При старте Alembic создаст таблицы в пустой базе, затем запустится API.
3. Проверьте `https://<имя-сервиса>.onrender.com/health/ready`. После простоя первый запрос может занять около минуты. Проверка самого процесса в Render использует `/health/live`, а `/health/ready` выполняет запрос к базе.
4. Для проверки провайдеров задайте их переменные в Render. Для Яндекс ID можно использовать существующий HTTPS-адрес возврата, добавив облачный пакет в файл Android App Links. Для Google зарегистрируйте облачный Android-клиент на `app.medicationtracker.debug.cloud` с SHA-1 сертификата debug APK и укажите его ID в `GOOGLE_OAUTH_ANDROID_CLIENT_IDS`. Web Client ID указывается в `GOOGLE_OAUTH_CLIENT_ID`.

Облачная отладочная сборка Android создаётся командой `gradlew.bat :app:assembleDebug -PtrackerCloudUrl=https://<имя-сервиса>.onrender.com -PtrackerYandexCallbackHost=<домен-возврата>`. Она устанавливается рядом с локальной отладочной версией и хранит свои данные и сессии отдельно.

## Контракт первого этапа

| Метод и путь | Назначение |
|---|---|
| `GET /health/live` | Проверить, что API запущен |
| `GET /health/ready` | Проверить соединение с PostgreSQL и наличие таблицы профилей |
| `GET /v1/me` | Получить ID своего аккаунта |
| `DELETE /v1/session` | Отозвать текущую сессию |
| `POST /v1/profiles` | Создать профиль с полем `name` |
| `GET /v1/profiles` | Получить свои профили |
| `GET /v1/profiles/{profile_id}` | Получить свой профиль |
| `PATCH /v1/profiles/{profile_id}` | Переименовать свой профиль |
| `GET /v1/profiles/{profile_id}/snapshot` | Получить данные профиля и номер версии |
| `PUT /v1/profiles/{profile_id}/snapshot` | Сохранить данные с проверкой версии |

Для нового профиля `GET` возвращает `{"revision":0,"snapshot":null}`. `PUT` принимает текущий `revision` и `snapshot` как строку JSON формата резервной копии v2 без настроек устройства. При устаревшей версии сервер возвращает `409` и сохраняет текущие данные.

Владелец определяется по сессии. Попытка открыть чужой профиль возвращает тот же HTTP 404, что и запрос отсутствующего профиля. В PostgreSQL хранится хеш токена.

## Вход через Google и Яндекс ID

Для Google задайте `GOOGLE_OAUTH_CLIENT_ID` (серверный OAuth Client ID). Если провайдер указывает Android-клиент в поле `azp`, внесите ID разрешённых Android-клиентов в `GOOGLE_OAUTH_ANDROID_CLIENT_IDS` через запятую.

Для Яндекса задайте `YANDEX_OAUTH_CLIENT_ID` и зарегистрированный `YANDEX_OAUTH_REDIRECT_URI`. Приложению нужен доступ к полю ID профиля. Если конфигурация Яндекса требует секрет, задайте `YANDEX_OAUTH_CLIENT_SECRET` только на сервере.

1. Вызовите `POST /v1/auth/google/start` или `POST /v1/auth/yandex/start`. Ответ содержит `state` и `proof`. Храните их локально до завершения попытки.
2. Для Google передайте `state` как nonce и публичный `client_id` как Web Client ID в Credential Manager, затем получите ID-токен. Для Яндекса откройте `authorization_url` во внешнем браузере. Клиент, обрабатывающий зарегистрированный callback, должен сверить возвращённый `state` с сохранённым значением.
3. Передайте `state`, `proof` и `credential` в `POST /v1/auth/{provider}/exchange` по HTTPS. Для Google значение `credential` — ID-токен, для Яндекса — код авторизации. Сервер возвращает свой Bearer-токен со сроком 24 часа. При ошибке провайдера начните новую попытку.

Попытка входа действует пять минут и используется один раз. Повторный вход через тот же идентификатор провайдера открывает прежний аккаунт. Совпадение email у разных провайдеров не связывает аккаунты.

## Интеграционные тесты

Установите зависимости из `requirements-test.txt` и передайте строку подключения **отдельной тестовой** PostgreSQL через `TEST_DATABASE_URL`. Выполните `python -m pytest -q` из `backend`. Роль тестовой базы должна иметь право создавать схемы. Каждый тест создаёт схему с уникальным именем, применяет миграции и удаляет только созданную им схему.
