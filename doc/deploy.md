# Развёртывание Lab 3

Квоты диска, ограничения JVM и проверка стенда описаны в [Helios deployment limits](../docs/helios-limitations.md).

CI в GitHub Actions только собирает проект и запускает тесты. Деплой выполняется локальной командой из корня репозитория:

```bash
./deploy.sh
```

Скрипт проверяет SSH-доступ к обоим аккаунтам, запускает сборку и полный набор тестов через Docker Compose, затем выкладывает проверенные артефакты и применяет миграции. Контейнеры локального стенда останавливаются Gradle-задачами после проверок.

После запуска WildFly и второй копии Spring скрипт `run-lab3-caller.sh` запускает один HAProxy. Он обслуживает HTTPS на `61815` и дополнительный вход `61811`, если задан `SOA_PROXY_PORT`. При первом обновлении новый процесс заменяет шлюз и прежний отдельный прокси. PID сохраняется в `run/haproxy.pid`.

## Что нужно подготовить один раз

1. На локальной машине установлены Java 17+, Bun, Docker Desktop, Python 3, SSH и rsync. Docker должен быть запущен.
2. В `~/.ssh/config` есть алиасы `helios` и `helios2` с нужными пользователями, SSH-портом и ключами. Ключи доступны через `ssh-agent` или системный Keychain. Проверить можно командами `ssh helios true` и `ssh helios2 true`.
3. На серверах должны быть доступны PostgreSQL и пользовательский S3 endpoint; deploy поднимает WildFly/Consul, а HAProxy собирается в каталоге пользователя. На обоих аккаунтах находятся приватные `.orgdirectory.env`; на основном аккаунте также нужен приватный `.env`. Примеры — `wildfly/.orgdirectory.env.example` и `wildfly/.env.example`.
4. Новые роли и схемы PostgreSQL не нужны. Каждый аккаунт подключается существующим DB login без `currentSchema` в JDBC URL: PostgreSQL выбирает схему этого пользователя по умолчанию. У обоих пользователей должны быть права `USAGE` и `CREATE` в собственной схеме.
5. Оба `.orgdirectory.env` указывают на общую базу, общий доступный S3 bucket и один Consul agent, но содержат собственные DB login/password. `ORGANIZATION_INTERNAL_TOKEN` совпадает с `SOA_INTERNAL_API_TOKEN` основного `.env`. Установить права `0600`. Liquibase запускается отдельно в каждой схеме.

Пути, алиасы и адрес gateway можно переопределить окружением перед запуском. Например:

```bash
HOST=helios SECOND_HOST=helios2 PUBLIC_HOST=helios.cs.ifmo.ru ./deploy.sh
```

По умолчанию используются значения `REMOTE_DIR`, `SECOND_DIR`, портов и адреса из `deploy-wildfly.sh`. Скрипт не принимает пароли как аргументы, не загружает их в GitHub и не копирует серверные env-файлы. Они остаются только на серверах.

Полная схема отдельных PostgreSQL-схем аккаунтов, общих S3/Consul и ограничений Helios описана в [docs/lab3-redesign.md](../docs/lab3-redesign.md).

## Проверка и остановка локального стенда

```bash
./gradlew lab3StackUp
curl -k https://localhost:62812/ui/
curl -k https://localhost:62812/orgdirectory/order/name/false
./gradlew lab3StackDown
```

Интеграционные тесты сами поднимают Docker Compose и останавливают контейнеры после завершения. Обычная остановка сохраняет named volumes. Для явного удаления локальных тестовых данных существует `./gradlew lab3StackReset`.
