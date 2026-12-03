# Развёртывание Lab 3

Квоты диска, ограничения JVM и проверка стенда описаны в [Helios deployment limits](../docs/helios-limitations.md).

CI в GitHub Actions только собирает проект и запускает тесты. Деплой выполняется локальной командой из корня репозитория:

```bash
./deploy.sh
```

Скрипт проверяет SSH-доступ к обоим аккаунтам, собирает артефакты, выкладывает их и применяет миграции. Локальные E2E-тесты запускаются отдельно по [инструкции E2E](../e2e-tests/README.md).

После запуска WildFly и второй копии Spring скрипт `run-lab3-caller.sh` запускает один HAProxy. Он обслуживает HTTPS на `61815` и дополнительный вход `61811`, если задан `SOA_PROXY_PORT`. При первом обновлении новый процесс заменяет шлюз и прежний отдельный прокси. PID сохраняется в `run/haproxy.pid`.

## Что нужно подготовить один раз

1. На локальной машине установлены Java 17+, Bun, Python 3, SSH и rsync.
2. В `~/.ssh/config` есть алиасы `helios` и `helios2` с нужными пользователями, SSH-портом и ключами. Ключи доступны через `ssh-agent` или системный Keychain. Проверить можно командами `ssh helios true` и `ssh helios2 true`.
3. На серверах должны быть доступны PostgreSQL и пользовательский S3 endpoint; deploy поднимает WildFly/Consul, а HAProxy собирается в каталоге пользователя. На обоих аккаунтах находятся приватные `.orgdirectory.env`; на основном аккаунте также нужен приватный `.env`. Примеры — `wildfly/.orgdirectory.env.example` и `wildfly/.env.example`.
4. Новые роли и схемы PostgreSQL не нужны. Каждый аккаунт подключается существующим DB login без `currentSchema` в JDBC URL: PostgreSQL выбирает схему этого пользователя по умолчанию. У обоих пользователей должны быть права `USAGE` и `CREATE` в собственной схеме.
5. Оба `.orgdirectory.env` указывают на общую базу, общий доступный S3 bucket и содержат собственные DB login/password. `ORGANIZATION_INTERNAL_TOKEN` совпадает с `SOA_INTERNAL_API_TOKEN` основного `.env`. Установить права `0600`. Liquibase запускается отдельно в каждой схеме.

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

## Сборка MinIO для Helios

`./scripts/build-freebsd-minio.sh` собирает `build/minio-freebsd-amd64/minio`
в Docker на локальной машине. FreeBSD-бинарник и Linux-образ E2E используют
один Go toolchain и один релиз MinIO из `e2e-tests/helios/Minio.Dockerfile`.

Для первоначальной установки проверьте свободное место в квоте основного
аккаунта и скопируйте бинарник. Для обновления уже установленного MinIO
запланируйте отдельное окно обслуживания и проверьте свободное место для
временной копии бинарника.

```bash
./scripts/build-freebsd-minio.sh
ssh helios 'mkdir -p ~/.local/soa-lab3/bin'
rsync -pt build/minio-freebsd-amd64/minio helios:.local/soa-lab3/bin/minio
ssh helios '~/.local/soa-lab3/bin/minio --version'
```

Создайте приватный `$REMOTE_DIR/.minio.env` с правами `0600` и значениями
`MINIO_ROOT_USER` и `MINIO_ROOT_PASSWORD`. Deploy запускает MinIO из
установленного бинарника и переиспользует уже работающую службу.
## Consul на двух аккаунтах

Установите Consul на обоих аккаунтах в `~/.local/bin/consul` перед первым
деплоем. Используйте ту же версию на обоих аккаунтах. Проверенный бинарник
можно скопировать с основного аккаунта на второй через локальную машину.
Перед копированием проверьте свободное место второго аккаунта.

Deploy запускает по одному независимому Consul agent на аккаунт. Оба
агента используют один набор определений сервисов и самостоятельно
проверяют MinIO, WildFly и обе реплики Spring. Основной API/DNS слушает
`127.0.0.1:61818`/`61822`, второй — `127.0.0.1:61825`/`61829`.
HAProxy запрашивает SRV у обоих агентов. Spring начинает с агента своего
аккаунта и переключается на другой при ошибке Consul HTTP API.

Адреса MinIO и WildFly обновляются в фоне через blocking query с
`wait=30s`. При ошибке запроса сохраняется последний успешный список.
До первого успешного ответа используется настроенный резервный адрес.
При успешном ответе без здоровых экземпляров MinIO используется
`ORGDIR_S3_ENDPOINT`, а для Organization Service возвращается HTTP 503.
Если меняете `MINIO_ADDRESS` в `.minio.env`, обновите резервный адрес на
обоих аккаунтах. HAProxy сохраняет прямой HTTPS-адрес WildFly как резервный.

Оба аккаунта работают на одной машине. Схема покрывает остановку отдельного
процесса Consul. При перезагрузке Helios останавливаются оба агента.

## Проверка после деплоя

`deploy.sh` после выкладки открывает временный SSH-туннель к HTTPS gateway,
проверяет TLS и сверяет OpenAPI-документы и XML-ответы. Затем он выводит
статусы проверок обоих агентов Consul, включая MinIO, WildFly и обе реплики Spring.
Команда завершается с ошибкой, если проверка API не прошла, ожидаемый сервис
отсутствует или у сервиса есть проверка без статуса `passing`.

Проверки можно повторить отдельно. Для OpenAPI установите зависимости из
`e2e-tests/requirements.txt`.

```bash
./e2e-tests/scripts/verify-helios-openapi.sh
python3 scripts/check-helios-consul.py
HOST=helios2 REMOTE_DIR=/home/studs/s408614/soa-lab3 python3 scripts/check-helios-consul.py
```

Проверки с записью данных, очисткой таблиц и имитацией сбоев выполняются
в локальном Compose. Проверка Helios выполняет только GET-запросы.
