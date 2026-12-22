# UML Orbis (ЛР2)

Исходники PlantUML: [диаграмма классов](uml/classes.puml), [диаграмма пакетов](uml/packages.puml). Для рендера используйте плагин PlantUML в IntelliJ IDEA или `java -jar plantuml.jar -tsvg docs/uml/*.puml`. Диаграммы описывают восстановленную версию ЛР1 и добавления ЛР2.

## Новые сущности и ключевые связи

```mermaid
classDiagram
  Person *-- Coordinates
  Person "0..*" --> "0..1" Location
  AppUser --> Role
  ImportOperation "0..*" --> "1" AppUser
  ImportOperation --> ImportStatus
  ImportApi --> ImportService
  ImportApi --> ImportHistoryService
  ImportService --> ImportParser
  ImportService --> ImportHistoryService
  ImportService --> MutationTransactions
  ImportService --> PersonUniquenessService
  ImportService --> PersonRepository
  ImportService --> LocationRepository
  ImportService --> ImportOperationRepository
  ImportHistoryService --> ImportOperationRepository
  ImportHistoryService --> AppUserRepository
  PersonService --> MutationTransactions
  LocationService --> MutationTransactions
  SpecialOperationsService --> MutationTransactions
  PersonService --> PersonUniquenessService
  LocationService --> PersonUniquenessService
  PersonUniquenessService --> BusinessRules
  PersonUniquenessService --> PersonRepository
  PersonUniquenessService --> LocationRepository
  ImportOperationRepository --> ImportOperation
  PersonRepository --> Person
  LocationRepository --> Location
```

## Пакеты

```mermaid
flowchart TD
  UI[Thymeleaf / JS] --> WEB[web]
  WEB --> API[api]
  WEB --> S[service]
  WEB --> M[model]
  API --> M
  S --> API
  S --> R[repository]
  S --> M
  S --> TX[Spring TransactionTemplate]
  S --> T[Tomlj]
  R --> M
  R --> PG[(PostgreSQL)]
  C[config] --> R
  C --> S
  C --> M
  RT[realtime] --> S
  RT --> UI
```

## Транзакция импорта

```mermaid
sequenceDiagram
  actor U as Пользователь
  participant A as ImportApi
  participant S as ImportService
  participant H as ImportHistoryService
  participant T as MutationTransactions
  participant P as PostgreSQL
  U->>A: POST multipart TOML
  A->>S: execute(file)
  S->>H: start(fileName)
  H->>P: IN_PROGRESS / COMMIT
  S->>S: Parse, validate
  S->>T: write
  T->>P: BEGIN + read/check/insert
  alt Все записи корректны
    T->>P: SUCCESS + count, COMMIT
    T-->>S: результат
    S-->>A: 201 + SUCCESS
  else Ошибка данных или конфликта
    T->>P: ROLLBACK
    S->>H: fail(id, reason)
    H->>P: FAILED / COMMIT
    S-->>A: 409 / 422 / 500 + FAILED
  end
  A-->>U: результат и ID операции
```
