# soa

Вариант 67303

Внимание! У разных вариантов разный текст задания!

Разработать спецификацию в формате OpenAPI для набора веб-сервисов, реализующего следующую функциональность:

Первый веб-сервис должен осуществлять управление коллекцией объектов. В коллекции необходимо хранить объекты класса Organization, описание которого приведено ниже:

public class Organization {
    private int id; //Значение поля должно быть больше 0, Значение этого поля должно быть уникальным, Значение этого поля должно генерироваться автоматически
    private String name; //Поле не может быть null, Строка не может быть пустой
    private Coordinates coordinates; //Поле не может быть null
    private java.time.LocalDate creationDate; //Поле не может быть null, Значение этого поля должно генерироваться автоматически
    private Integer annualTurnover; //Поле может быть null, Значение поля должно быть больше 0
    private String fullName; //Поле может быть null
    private OrganizationType type; //Поле не может быть null
    private Address postalAddress; //Поле не может быть null
}

public class Coordinates {
    private float x;
    private long y;
}

public class Address {
    private String street; //Длина строки не должна быть больше 158, Поле не может быть null
}

public enum OrganizationType {
    COMMERCIAL,
    TRUST,
    PRIVATE_LIMITED_COMPANY,
    OPEN_JOINT_STOCK_COMPANY;
}

Веб-сервис должен удовлетворять следующим требованиям:

    API, реализуемый сервисом, должен соответствовать рекомендациям подхода RESTful.
    Необходимо реализовать следующий базовый набор операций с объектами коллекции: добавление нового элемента, получение элемента по ИД, обновление элемента, удаление элемента, получение массива элементов.
    Операция, выполняемая над объектом коллекции, должна определяться методом HTTP-запроса.
    Операция получения массива элементов должна поддерживать возможность сортировки и фильтрации по любой комбинации полей класса, а также возможность постраничного вывода результатов выборки с указанием размера и порядкового номера выводимой страницы.
    Все параметры, необходимые для выполнения операции, должны передаваться в URL запроса.
    Информация об объектах коллекции должна передаваться в формате xml.
    В случае передачи сервису данных, нарушающих заданные на уровне класса ограничения целостности, сервис должен возвращать код ответа http, соответствующий произошедшей ошибке.

Помимо базового набора, веб-сервис должен поддерживать следующие операции над объектами коллекции:

    Сгруппировать объекты по значению поля name, вернуть количество элементов в каждой группе.
    Вернуть количество объектов, значение поля annualTurnover которых меньше заданного.
    Вернуть массив уникальных значений поля annualTurnover по всем объектам.

Эти операции должны размещаться на отдельных URL.

Второй веб-сервис должен располагаться на URL /orgdirectory, и реализовывать ряд дополнительных операций, связанных с вызовом API первого сервиса:

    /filter/employees/{min-employees-count}/{max-employees-count} : отфильтровать организации по количеству сотрудников
    /order/{param-name}/{desc} : вывести список организаций отсортированных по заданному полю в порядке возрастания / убывания

Эти операции также должны размещаться на отдельных URL.

Для разработанной спецификации необходимо сгенерировать интерактивную веб-документацию с помощью Swagger UI. Документация должна содержать описание всех REST API обоих сервисов с текстовым описанием функциональности каждой операции. Созданную веб-документацию необходимо развернуть на сервере helios.
Вопросы к защите лабораторной работы №1

    Подходы к проектированию приложений. "Монолитная" Обновили главную ссылку на подписку, Если ранее она у вас не добавлялась - попробуйте сейчаси сервис-ориентированная архитектура.
    Понятие сервиса. Общие свойства сервисов.
    Основные принципы SOA. Подходы к реализации SOA, стандарты и протоколы.
    Общие принципы построения и элементы сервис-ориентированных систем.
    Понятие веб-сервиса. Определение, особенности, отличия от веб-приложений.
    Категоризация веб-сервисов. RESTful и SOAP. Сходства и отличия, области применения.
    RESTful веб-сервисы. Особенности подхода. Понятия ресурса, URI и полезной нагрузки (payload).
    Виды RESTful-сервисов. Интерпретация методов HTTP в RESTful.
    Правила именования ресурсов в RESTful сервисах.
    Спецификация RESTful-сервисов. Стандарт OpenAPI.
    Автодокументирование RESTful-сервисов. Swagger Editor, Swagger UI (и Swagger Codegen).
    Архитектурный принцип HATEOAS.

# Лабораторная работа №2

Вариант 67321 — лабораторная работа №2

Внимание! У разных вариантов разный текст задания!

На основе разработанной в рамках лабораторной работы №1 спецификации реализовать два веб-сервиса и использующее их API клиентское приложение.

## Требования к реализации и развёртыванию сервисов

Первый («вызываемый») веб-сервис должен быть реализован на фреймворке JAX-RS и развёрнут в окружении под управлением сервера приложений WildFly.

Второй веб-сервис должен быть реализован на фреймворке JAX-RS, развёрнут в окружении под управлением ещё одного экземпляра сервера приложений WildFly и вызывать REST API первого сервиса.

Для обоих сервисов необходимо реализовать все функции, задокументированные в API, в строгом соответствии со спецификацией. Доступ к обоим сервисам должен осуществляться по протоколу HTTPS с самоподписанным сертификатом сервера. Доступ к сервисам по нешифрованному протоколу HTTP должен быть запрещён.

## Требования к клиентскому приложению

Клиентское приложение может быть написано на любом веб-фреймворке, который можно запустить на сервере helios. Приложение должно обеспечивать полный набор возможностей, предоставляемых API обоих сервисов, включая сортировку, фильтрацию и постраничный вывод элементов коллекции.

Приложение должно преобразовывать передаваемые сервисами данные в человеко-читаемый вид: например, параграф текста или таблицу. Клиентское приложение должно информировать пользователя об ошибках, возникающих на стороне сервисов, в частности, о передаче сервису невалидных данных.

Оба веб-сервиса и клиентское приложение должны быть развёрнуты на сервере helios.

## Дополнительные замечания по спецификации Lab 1

Модель и API должны соответствовать спецификации лабораторной работы №1. У `Organization` в ней нет поля количества сотрудников, а операция второго сервиса `/orgdirectory/filter/employees/{min-employees-count}/{max-employees-count}` использует это число для фильтрации. Реализацию этой операции нужно согласовать со спецификацией Lab 1. Изменения модели `Organization` требуют обновления спецификации.

# Lab 3 redesign — variant 67332

Lab 3 keeps the previous XML APIs and adds a bounded payroll report workflow to OrgDirectory. The redesign removes the per-organization employee request loop, snapshots payroll data in one upstream query, queues CPU-heavy scenario calculations, caches results by source revision, and stores private PDF/CSV objects in S3-compatible storage. A mock 1C adapter backed by MinIO demonstrates document submission and a single approval/rejection decision.

The local full stack is in `wildfly/compose.yaml`: WildFly, Consul, PostgreSQL, two Spring Boot replicas, HAProxy and MinIO. The Spring replicas share one private MinIO bucket for the report queue, cache, idempotency keys, documents, and report files. `lab3StackDown` and test cleanup stop containers but preserve named volumes; `lab3StackReset` removes both volumes and all local test data.

```bash
./gradlew lab3Bundle
./gradlew lab3StackUp
# UI/gateway:          https://localhost:62812/ui/
# Organization API:    https://localhost:62811/organizations
# OrgDirectory API:    https://localhost:62812/orgdirectory/...
./gradlew lab3StackDown
```

The user interface includes a payroll scenario form, async status polling, CSV/PDF downloads and the mock document workflow. The calculation is explicitly a scenario model: the existing `salary` field has no currency or period metadata, so this version assumes monthly RUB and uses submitted growth/volatility assumptions. It is not a trained statistical forecast.

CI builds and tests each push and pull request. Run the local verification commands separately from deployment. With SSH aliases `helios` and `helios2` configured, `./deploy.sh` builds the release, deploys to both accounts, then runs the live OpenAPI smoke checks over SSH and checks both Consul catalogs. Server TLS keys, database passwords and `.orgdirectory.env` stay on the servers. See the [redesign and deployment guide](docs/lab3-redesign.md) for prerequisites.

The Helios aliases `helios` and `helios2` are separate accounts on the same physical host. WildFly stores organization and employee data in PostgreSQL. Both Spring replicas share the MinIO bucket and HAProxy can route a report flow to either replica. The accounts run independent Consul agents with the same service definitions and health checks. See the [migration instructions](docs/lab3-redesign.md#migrating-existing-orgdirectory-state) before switching an existing installation.

Useful commands:

```bash
./gradlew test                         # unit tests and base Compose E2E
./gradlew :e2e-tests:openapiExamples   # contract examples against the Compose stack
./gradlew :e2e-tests:heliosE2e         # isolated Helios topology and resource budget checks
./scripts/package-release.sh          # build an immutable tar.gz release
./deploy.sh                           # build, deploy and run live checks
```

Frontend development uses Bun 1.3+ and Java 17+:

```bash
cd frontend
bun install --frozen-lockfile
bun run dev
bun run codegen
bun run build
```
