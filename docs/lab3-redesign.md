# Переработка Lab 3: отчёты, очередь и CI/CD

## Цель

Сохранить публичные XML API лабораторных работ 1–2 и сделать OrgDirectory полезным отдельным сервисом: добавить ограниченную CPU-heavy обработку отчётов, общую очередь и кэш для двух экземпляров, хранение готовых файлов в S3-совместимом объектном хранилище и демонстрационный документооборот. Локальный интеграционный стенд должен воспроизводить эту схему. Push в `main` должен сначала собрать и проверить неизменяемый релиз, а затем — только при включённом GitHub deployment gate — развернуть его на двух аккаунтах Helios.

## Развёртывание сейчас

```mermaid
flowchart LR
  Browser[Browser and React UI] -->|HTTPS :61815| Proxy[HAProxy gateway]
  Proxy -->|/organizations, /ui| WildFly[WildFly: JAX-RS WAR + EJB JAR]
  Proxy -->|/orgdirectory/*| Caller1[Spring Boot replica 1 :61816]
  Proxy -->|/orgdirectory/*| Caller2[Spring Boot replica 2 :61817]
  Caller1 -->|Consul DNS and HTTPS| WildFly
  Caller2 -->|Consul API and HTTPS| WildFly
  Caller1 --> SharedDB[(Shared PostgreSQL)]
  Caller2 --> SharedDB
  Caller1 --> SharedS3[(Private S3-compatible store)]
  Caller2 --> SharedS3
  WildFly --> SharedDB
  Caller1 -. register and health .-> Consul[Consul agent]
  Caller2 -. register and health .-> Consul
  WildFly -. register .-> Consul
```

`helios` and `helios2` are separate user accounts on one physical Helios machine. The two Spring JVMs have separate homes and process quotas, but share the same loopback interface and host ports. This is two application instances, not physical multi-node fault tolerance. Both instances must point to the same PostgreSQL database/schema, the same private S3 bucket, and the same Consul agent. A service address registered as `127.0.0.1` is correct only while both accounts run on that same machine. If they move to different machines, configure reachable service addresses, Consul connectivity, the WildFly endpoint and HAProxy backend addresses together.

The public Lab 2 URLs, methods, XML payloads and status codes remain intact. The UI is served from WildFly at `/ui/`; the gateway sends directory and report paths to Spring after removing `/orgdirectory`.

## Как уменьшается лавина запросов

### Фильтр сотрудников

Раньше Spring сначала получал страницы организаций, затем делал отдельный HTTP-запрос за сотрудниками для каждой организации. Это давало схему `1 + N` сетевых запросов и создавало нагрузку как на сеть, так и на WildFly.

Теперь внутренний endpoint Organization Service считает число сотрудников коррелированным SQL-подзапросом и возвращает только подходящую страницу. Spring получает страницы по 100 организаций. Для 101 результата это два вызова, а не 102; численность не материализует все строки сотрудников в Spring.

### Формирование отчёта

1. `POST /orgdirectory/reports/payroll-forecast` принимает XML с горизонтом, количеством сценариев, допущениями роста/волатильности и seed. Обязателен `Idempotency-Key`.
2. Spring проверяет диапазоны и внутренний ключ доступа. Одним запросом к Organization Service получает согласованный payroll snapshot: revision, количество организаций и сотрудников, суммы и категории зарплат.
3. Spring отвечает `202 Accepted` и `Location`, записывает задание в общую PostgreSQL очередь и быстро освобождает HTTP-поток.
4. Фоновые workers обеих реплик забирают задания через `FOR UPDATE SKIP LOCKED` и ограниченную lease. Один и тот же job не исполняется одновременно двумя репликами.
5. Worker считает bounded Monte Carlo сценарии, сохраняет CSV/PDF в приватный S3 bucket, а результат и S3 object keys — в PostgreSQL.
6. Клиент опрашивает `GET /orgdirectory/reports/{id}` и после `COMPLETED` может скачать `GET /orgdirectory/reports/{id}/file?format=csv|pdf`.

Максимум — 36 месяцев и 50 000 симуляций на запрос; каждая реплика запускает один CPU worker; глобальная очередь принимает не более 100 активных заданий. Повторный ключ с тем же телом возвращает прежнее задание, с другим телом — `409`. Результат кэшируется 90 дней по исходной revision, параметрам и версии алгоритма. Statement-level triggers увеличивают revision при INSERT/UPDATE/DELETE/TRUNCATE организаций и сотрудников один раз на SQL statement, чтобы массовые записи не сериализовались на счётчике по одной строке. Lease истекает через 5 минут; сбой повторяется не более трёх раз с задержкой, после чего статус становится `FAILED`.

`Employee.salary` не содержит ни валюты, ни периода, ни истории. Поэтому реализация явно трактует доступные значения как месячные RUB, считает отчёт сценарным расчётом с введёнными пользователем предположениями и не называет его статистическим прогнозом. Отсутствующие зарплаты учитываются отдельно, отрицательные и не конечные значения исключаются. Это допущение нужно согласовать с преподавателем и предметной областью перед использованием реальных данных.

### Кэш, очередь и отказоустойчивость

- PostgreSQL хранит очередь, lease, идемпотентность, кэш метаданных и статусы документооборота. Это общее состояние обеих Spring реплик.
- S3 хранит отчётные объекты. Bucket создаётся закрытым по умолчанию; публичная политика в проекте не добавляется.
- При полном лимите очередь отвечает `429`. При отсутствии корректных зарплат endpoint отвечает `422`.
- При недоступной БД или S3 readiness `/health` возвращает `503`. Consul исключает экземпляр из пула после неуспешной проверки.
- Если Consul API временно недоступен, Spring использует настроенный `ORGANIZATION_SERVICE_URL`; если Consul доступен, но healthy Organization Service не найден, запрос завершается ошибкой доступности.
- После потери worker-реплики задание станет доступно после истечения lease. Повторная загрузка файлов использует стабильные object keys, поэтому retry не создаёт дубликатов объектов.

### Документооборот

После готовности отчёта его можно передать в `OneCAdapter`. Сейчас используется `MockOneCAdapter`: он записывает демонстрационную ссылку и принимает одно решение `APPROVED` или `REJECTED`. Статусы и журнал событий хранятся в PostgreSQL. Это интерфейс будущей интеграции, а не подключение к реальной 1С.

## Локальная среда

`wildfly/compose.yaml` запускает WildFly, Consul, PostgreSQL, две Spring реплики, HAProxy и RustFS. Docker Compose проект имеет стабильное имя `soa-lab3`, чтобы разные worktree использовали общие host ports и одна команда cleanup не оставляла второй набор контейнеров.

```bash
./gradlew lab3Bundle
./gradlew lab3StackUp
# Browser/API gateway: https://localhost:62812/ui/
# WildFly API:          https://localhost:62811/organizations
# Directory/report API: https://localhost:62812/orgdirectory/...
./gradlew lab3StackDown
```

`lab3StackDown` и тестовые finalizers останавливают контейнеры, но оставляют PostgreSQL и RustFS volumes. `./gradlew lab3StackReset` удаляет эти локальные volumes вместе с данными и предназначен только для явного сброса тестовой среды. Compose credentials — локальные значения, они не должны переиспользоваться на сервере.

Интеграционный тест поднимает этот стек, проверяет прежние API, очередь, кэш, revision invalidation, CSV/PDF в RustFS, mock документооборот и отказывает plaintext HTTP. Тестовые Compose задачи последовательно останавливают стек после выполнения; Docker контейнеры не должны оставаться запущенными после теста.

## CI/CD

`.github/workflows/ci.yml` выполняет на push и pull request:

1. Gradle сборку и unit-тесты;
2. E2E через Docker Compose и проверку OpenAPI примеров;
3. упаковку tar.gz из артефактов уже проверенного commit SHA;
4. автоматический deploy только для push в `main`, если repository variable `HELIOS_DEPLOY_ENABLED` равна `true`.

Deploy использует GitHub Environment `helios`, последовательный concurrency group, отдельные SSH ключи аккаунтов и заранее закреплённый `known_hosts`. В deploy job нет `ssh-keyscan`, передачи server private TLS key, загрузки `.env` или паролей БД/S3. Деплой копирует артефакты и выполняет на сервере OrgDirectory Liquibase migrations перед запуском реплик. SQL-схемы Organization Service мигрируются самим WildFly при развертывании EAR.

### Настройка GitHub

Создать repository variable `HELIOS_DEPLOY_ENABLED=true` только после подготовки обеих учётных записей, общей БД и S3 endpoint. Настроить GitHub Environment `helios` без required reviewers, если нужен автоматический запуск без ручного подтверждения. Добавить следующие variables:

| Variable | Назначение |
| --- | --- |
| `HELIOS_SSH_HOST` | SSH имя/IP общей машины |
| `HELIOS_SSH_PORT` | SSH порт; например `2222` |
| `HELIOS_PRIMARY_USER` | пользователь первого аккаунта |
| `HELIOS_SECONDARY_USER` | пользователь второго аккаунта |
| `HELIOS_PRIMARY_DIR` | абсолютный home-путь первого runtime, например `/home/studs/s389491/soa-lab2` |
| `HELIOS_SECONDARY_DIR` | абсолютный home-путь второго runtime, например `/home/studs/s408614/soa-lab3` |
| `HELIOS_PUBLIC_HOST` | адрес публичного gateway |

Добавить environment secrets `HELIOS_PRIMARY_SSH_KEY`, `HELIOS_SECONDARY_SSH_KEY` и `HELIOS_KNOWN_HOSTS`. Последний должен содержать заранее проверенную host key запись для фактических host/port. SSH public keys нужно установить в `authorized_keys` соответствующих аккаунтов. Runner должен иметь сетевой маршрут к SSH порту Helios; это отдельно проверяется при первом запуске Actions.

На общем PostgreSQL один раз создать роль и schema по [ops/postgres/provision-orgdirectory-role.sql](../ops/postgres/provision-orgdirectory-role.sql), затем задать пароль роли через `psql \password soa_orgdirectory`. На обоих аккаунтах заранее создать `.orgdirectory.env` из `wildfly/.orgdirectory.env.example`, настроить один и тот же shared PostgreSQL/S3/Consul, одинаковый `ORGANIZATION_INTERNAL_TOKEN` и выполнить `chmod 600`. На основном аккаунте также нужен приватный `.env` для WildFly, включающий тот же `SOA_INTERNAL_API_TOKEN`; его пример — `wildfly/.env.example`. CI не передаёт эти файлы и не умеет безопасно создать отсутствующие серверные секреты.

### S3 на Helios

Локальный интеграционный S3 backend — RustFS в Docker. Текущие Helios аккаунты работают на общей FreeBSD машине без Docker/Podman, поэтому этот Compose контейнер не является production установкой и CI не ставит его на Helios. У обоих аккаунтов должен быть endpoint S3, доступный по сети, с постоянным хранилищем, отдельными credentials и приватным bucket. Можно разместить S3 backend на отдельном Linux узле или использовать уже доступный совместимый сервис. Если S3 endpoint ещё не готов, оставить `HELIOS_DEPLOY_ENABLED` выключенным: readiness Spring будет `503`, а деплой второго экземпляра не пройдёт.

`deploy-wildfly.sh` ожидает Java 17+, SSH/rsync, рабочий PostgreSQL, Consul и HAProxy на сервере. Он не устанавливает PostgreSQL или S3 storage и не меняет удалённые системные firewall правила.

## Ключевые файлы

- `spring-orgdirectory-service/src/main/kotlin/ru/ifmo/soa/reports/` — очередь, CPU расчёт, S3, mock документооборот.
- `organization-web/.../InternalLab3Resource.kt` — закрытые batch/snapshot endpoints.
- `organization-ejb/.../OrganizationRepository.kt` — SQL aggregation и изменение исходной revision.
- `wildfly/compose.yaml` — локальный полный стек.
- `scripts/package-release.sh`, `deploy-wildfly.sh`, `.github/workflows/ci.yml` — immutable release и deploy flow.
- `wildfly/.orgdirectory.env.example` и `wildfly/.env.example` — только шаблоны, без рабочих секретов.
