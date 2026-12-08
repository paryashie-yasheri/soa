# Переработка Lab 3: отчёты, очередь и CI/CD

## Цель

Сохранить публичные XML API лабораторных работ 1–2 и добавить ограниченную CPU-heavy обработку отчётов, асинхронную очередь и кэш, хранение готовых файлов в S3-совместимом объектном хранилище и демонстрационный документооборот. Локальный Compose и Helios используют общую очередь в MinIO. GitHub Actions проверяет изменения; локальный `./deploy.sh` собирает и выкладывает версию на два аккаунта.

## Развёртывание сейчас

```mermaid
flowchart LR
  browser["Browser"]

  subgraph helios_host["Helios · helios.cs.ifmo.ru"]
    subgraph primary["helios · s389491"]
      gateway["HAProxy<br/>HTTPS 61815 · legacy 61811"]
      wildfly["WildFly · 127.0.0.1:61813<br/>Organization Service and React UI"]
      caller1["OrgDirectory replica 1<br/>127.0.0.1:61816"]
      minio[("MinIO · 127.0.0.1:61823<br/>soa-reports bucket")]
      consul1["Standalone Consul · 127.0.0.1<br/>HTTP 61818 · DNS 61822"]
    end

    subgraph secondary["helios2 · s408614"]
      caller2["OrgDirectory replica 2<br/>127.0.0.1:61817"]
      consul2["Standalone Consul · 127.0.0.1<br/>HTTP 61825 · DNS 61829"]
    end

    postgres[("PostgreSQL · pg:5432<br/>studs database · s389491 schema")]
  end

  browser -->|"HTTPS"| gateway
  gateway -->|"/organizations and /ui/"| wildfly
  gateway -->|"/orgdirectory/"| caller1
  gateway -->|"/orgdirectory/"| caller2
  caller1 -->|"HTTPS"| wildfly
  caller2 -->|"HTTPS"| wildfly
  caller1 -->|"Report state and files"| minio
  caller2 -->|"Report state and files"| minio
  wildfly -->|"JDBC"| postgres

  gateway -. "DNS lookup" .-> consul1
  gateway -. "DNS lookup" .-> consul2
  caller1 -. "HTTP discovery" .-> consul1
  caller1 -.-> consul2
  caller2 -. "HTTP discovery" .-> consul2
  caller2 -.-> consul1
```

[Mermaid source](diagram/helios.mmd)

`helios` and `helios2` are separate Unix accounts on one physical Helios machine. Both Spring JVMs use the same private MinIO bucket. HAProxy can route report and document requests to either replica. WildFly uses the PostgreSQL schema of `s389491`. Each Consul agent runs its own catalog and checks the same services. HAProxy and OrgDirectory can still discover services when either agent stops. A registered address of `127.0.0.1` is valid only on this host.

The public Lab 2 URLs, methods, XML payloads and status codes remain intact. The UI is served from WildFly at `/ui/`; the gateway sends directory and report paths to Spring after removing `/orgdirectory`.

## Как уменьшается лавина запросов

### Фильтр сотрудников

Раньше Spring сначала получал страницы организаций, затем делал отдельный HTTP-запрос за сотрудниками для каждой организации. Это давало схему `1 + N` сетевых запросов и создавало нагрузку как на сеть, так и на WildFly.

Теперь внутренний endpoint Organization Service считает число сотрудников коррелированным SQL-подзапросом и возвращает только подходящую страницу. Spring получает страницы по 100 организаций. Для 101 результата это два вызова, а не 102; численность не материализует все строки сотрудников в Spring.

### Формирование отчёта

1. `POST /orgdirectory/reports/payroll-forecast` принимает XML с горизонтом, количеством сценариев, допущениями роста/волатильности и seed. Обязателен `Idempotency-Key`.
2. Spring проверяет диапазоны и внутренний ключ доступа. Одним запросом к Organization Service получает согласованный payroll snapshot: revision, количество организаций и сотрудников, суммы и категории зарплат.
3. Spring отвечает `202 Accepted` и `Location`, сохраняет задание в общей очереди в MinIO перед отправкой ответа.
4. Фоновые workers обеих реплик получают lease через условную запись по ETag. При конфликте реплика читает актуальное состояние и повторяет операцию.
5. Worker считает bounded Monte Carlo сценарии, сохраняет CSV/PDF в приватный S3 bucket, а результат и ключи файлов — в объекте состояния MinIO.
6. Клиент опрашивает `GET /orgdirectory/reports/{id}` и после `COMPLETED` может скачать `GET /orgdirectory/reports/{id}/file?format=csv|pdf`.

Максимум — 36 месяцев и 50 000 симуляций на запрос; каждая реплика запускает один CPU worker. Общая очередь принимает не более 100 активных заданий. Повторный ключ с тем же телом в той же очереди возвращает прежнее задание, с другим телом — `409`. Результат кэшируется 90 дней по исходной revision, параметрам и версии алгоритма. Statement-level triggers увеличивают revision при INSERT/UPDATE/DELETE/TRUNCATE организаций и сотрудников один раз на SQL statement, чтобы массовые записи не сериализовались на счётчике по одной строке. Lease истекает через 5 минут; сбой повторяется не более трёх раз с задержкой, после чего статус становится `FAILED`.

`Employee.salary` не содержит ни валюты, ни периода, ни истории. Поэтому реализация явно трактует доступные значения как месячные RUB, считает отчёт сценарным расчётом с введёнными пользователем предположениями и не называет его статистическим прогнозом. Отсутствующие зарплаты учитываются отдельно, отрицательные и не конечные значения исключаются. Это допущение нужно согласовать с преподавателем и предметной областью перед использованием реальных данных.

### Кэш, очередь и отказоустойчивость

- MinIO хранит очередь, lease, идемпотентность, кэш и документооборот в одном JSON-объекте `orgdirectory/state-v1.json`. Условная запись сохраняет связанные изменения атомарно. Каждая операция читает весь снимок, а запись заменяет его целиком. История остаётся в снимке, поэтому объём чтения и записи растёт с числом отчётов.
- S3 хранит отчётные объекты. Bucket создаётся закрытым по умолчанию; публичная политика в проекте не добавляется.
- При полном лимите очередь отвечает `429`. При отсутствии корректных зарплат endpoint отвечает `422`.
- При недоступном MinIO readiness `/health` возвращает `503`. Consul исключает экземпляр из пула после неуспешной проверки.
- Если Consul API временно недоступен, Spring использует настроенный `ORGANIZATION_SERVICE_URL`; если Consul доступен, но healthy Organization Service не найден, запрос завершается ошибкой доступности.
- После потери worker-реплики задание станет доступно после истечения lease. У каждой попытки свои ключи файлов. После истечения lease worker не может опубликовать результат, а уже загруженные файлы этой попытки остаются в приватном bucket.

### Документооборот

После готовности отчёта его можно передать в `OneCAdapter`. Сейчас используется `MockOneCAdapter`: он записывает демонстрационную ссылку и принимает одно решение `APPROVED` или `REJECTED`. Статусы и журнал событий хранятся в MinIO. Это интерфейс будущей интеграции, а не подключение к реальной 1С.

## Локальная среда

`wildfly/compose.yaml` запускает WildFly, Consul, PostgreSQL, две Spring реплики, HAProxy и MinIO. Docker Compose проект имеет стабильное имя `soa-lab3`, чтобы разные worktree использовали общие host ports и одна команда cleanup не оставляла второй набор контейнеров.

```bash
./gradlew lab3Bundle
./gradlew lab3StackUp
# Browser/API gateway: https://localhost:62812/ui/
# WildFly API:          https://localhost:62811/organizations
# Directory/report API: https://localhost:62812/orgdirectory/...
./gradlew lab3StackDown
```

`lab3StackDown` и тестовые finalizers останавливают контейнеры, но оставляют PostgreSQL и MinIO volumes. `./gradlew lab3StackReset` удаляет эти локальные volumes вместе с данными и предназначен только для явного сброса тестовой среды. Compose credentials — локальные значения, они не должны переиспользоваться на сервере.

Интеграционный тест поднимает этот стек, проверяет прежние API, очередь, кэш, revision invalidation, CSV/PDF в MinIO, mock документооборот и отказывает plaintext HTTP. Тестовые Compose задачи последовательно останавливают стек после выполнения; Docker контейнеры не должны оставаться запущенными после теста.

## CI и ручной деплой

`.github/workflows/ci.yml` на push и pull request собирает проект, запускает unit/E2E тесты через Docker Compose и проверяет OpenAPI-примеры. У GitHub Actions нет SSH-ключей, паролей и шага деплоя.

Для выкладки запусти из корня репозитория:

```bash
./deploy.sh
```

Скрипт проверяет SSH-доступ, собирает EAR/WAR/JAR и PostgreSQL-драйвер и передаёт их в `deploy-wildfly.sh`. После выкладки скрипт проверяет OpenAPI через SSH-туннель и выводит статусы Consul. Локальные тесты запускаются отдельно.

По умолчанию используются SSH-алиасы `helios` и `helios2`, а пути runtime берутся из значений в `deploy-wildfly.sh`. Если нужны другие алиасы, каталоги или публичный адрес, их можно переопределить переменными окружения перед запуском, например:

```bash
HOST=helios SECOND_HOST=helios2 PUBLIC_HOST=helios.cs.ifmo.ru ./deploy.sh
```

Настрой локальные SSH-алиасы в `~/.ssh/config` и добавь соответствующие ключи в `ssh-agent`/Keychain. Скрипту не нужны GitHub secrets и ему нельзя передавать пароли аргументами командной строки. На серверах заранее должны находиться приватные `.env` и `.orgdirectory.env`; deploy передаёт только артефакты приложения, но не копирует секреты.

На Helios PostgreSQL нужен WildFly. Обе реплики OrgDirectory используют один MinIO endpoint и bucket из `.orgdirectory.env`. Для этого хранилища нужны условные записи `If-Match` и `If-None-Match`.

### Migrating existing OrgDirectory state

For an upgrade with existing reports, stop the old OrgDirectory replicas before exporting. Use the existing database credentials to export each legacy schema with tables for OrgDirectory. On Helios, export once per account if both have data. New installations can start with an empty bucket. For an import, create the private target bucket before uploading the state object.

```bash
umask 077
psql -XqAt -v ON_ERROR_STOP=1 -v schema=orgdirectory \
  -f scripts/orgdirectory/export-state.sql > local-state.json
python3 scripts/orgdirectory/merge-state.py local-state.json > state-v1.json
aws --endpoint-url "$ORGDIR_S3_ENDPOINT" s3api put-object \
  --bucket "$ORGDIR_S3_BUCKET" --key orgdirectory/state-v1.json \
  --content-type application/json --if-none-match '*' --body state-v1.json
```

Set the database connection through the usual PostgreSQL client configuration and the object store credentials through the AWS CLI configuration. Pass multiple exports to the merge script in order of precedence. If the same idempotency key was used in more than one schema, the first mapping wins and the script reports the conflict. Report and document IDs are preserved. When moving from RustFS or changing buckets, copy the existing `reports/` objects into the target bucket before importing metadata. The conditional upload requires an unused state key and preserves any state already present. Keep the legacy data until you verify downloads and document statuses on both replicas.

### S3 на Helios

Локальный Compose использует MinIO. На Helios deploy запускает уже установленный в домашнем каталоге MinIO под учётной записью `s389491`: API слушает `127.0.0.1:61823`, console — `127.0.0.1:61824`, данные лежат в `~/.local/share/soa-lab3/minio`. Секреты хранятся в приватных `.minio.env` и `.orgdirectory.env`; оба аккаунта используют один bucket через loopback. Это временный стенд для лабораторной, не production storage. После перезапуска самого процесса его можно запустить командой `bash /home/studs/s389491/soa-lab2/start-minio.sh`; deploy делает это автоматически.

`deploy.sh` ожидает Java 17+, Bun, Python 3, SSH и rsync локально. PostgreSQL должен быть доступен WildFly на основном аккаунте. На Helios deploy запускает пользовательский MinIO, при необходимости собирает HAProxy и использует пользовательский Consul/WildFly. Он не устанавливает системные пакеты, не меняет firewall и не передаёт серверные секреты.

## Ключевые файлы

- `spring-orgdirectory-service/src/main/kotlin/ru/ifmo/soa/reports/` — очередь, CPU расчёт, S3, mock документооборот.
- `organization-web/.../InternalLab3Resource.kt` — закрытые batch/snapshot endpoints.
- `organization-ejb/.../OrganizationRepository.kt` — SQL aggregation и изменение исходной revision.
- `wildfly/compose.yaml` — локальный полный стек.
- `deploy.sh`, `deploy-wildfly.sh`, `.github/workflows/ci.yml` — локальный deploy flow и CI проверки.
- `wildfly/.orgdirectory.env.example` и `wildfly/.env.example` — только шаблоны, без рабочих секретов.
