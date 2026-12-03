# Развёртывание Lab 3

Актуальная архитектура, схема взаимодействий, требования к shared PostgreSQL/S3/Consul, GitHub variables/secrets, локальные команды и ограничения Helios описаны в [docs/lab3-redesign.md](../docs/lab3-redesign.md).

## Краткий порядок настройки Helios

1. Подтвердить SSH-доступ GitHub runner к общей машине и установить отдельные SSH public keys для аккаунтов `helios` и `helios2`. Сверить и закрепить host key для SSH host/port.
2. Создать приватный каталог runtime в каждом аккаунте и установить Java 17+, `rsync`, Consul agent и HAProxy с TLS поддержкой в соответствии с серверными ограничениями.
3. Настроить основную WildFly конфигурацию из `wildfly/.env.example`. `SOA_INTERNAL_API_TOKEN` должен совпадать с `ORGANIZATION_INTERNAL_TOKEN` на обеих репликах.
4. Настроить PostgreSQL role/schema для очереди и S3 endpoint, достижимый из обоих аккаунтов. Настройки сохранить в `.orgdirectory.env` каждого аккаунта с правами `0600`; шаблон находится в `wildfly/.orgdirectory.env.example`.
5. Проверить локальный Compose стенд и тесты. До готовности shared PostgreSQL, S3 и обоих runtime homes оставить `HELIOS_DEPLOY_ENABLED` выключенным.
6. Настроить GitHub Environment `helios`, перечисленные в документации variables и SSH secrets. Чтобы deploy выполнялся автоматически, environment не должен требовать manual reviewer approval. После этого push в `main` сначала проходит CI и только затем запускает deploy job.

CI передаёт неизменяемый архив текущего commit, но не копирует приватные конфигурационные файлы и не устанавливает S3, PostgreSQL, Consul или системные firewall правила. Remote Liquibase migrations выполняются deploy скриптом на уже подготовленной PostgreSQL.

## Проверка и остановка локального стенда

```bash
./gradlew lab3StackUp
curl -k https://localhost:62812/ui/
curl -k https://localhost:62812/orgdirectory/order/name/false
./gradlew lab3StackDown
```

Интеграционные тесты сами поднимают Docker Compose и останавливают контейнеры после завершения. Обычная остановка сохраняет named volumes. Для явного удаления локальных тестовых данных существует `./gradlew lab3StackReset`.
