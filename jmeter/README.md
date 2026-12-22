# Исследование конкурентного доступа Orbis (ЛР2)

## Назначение

`orbis-concurrency.jmx` — JMeter Test Plan из 14 последовательных Thread Group. В каждой группе 2–100 потоков (переназначение — всегда 2), каждый создаёт отдельную HTTP-сессию, проходит настоящий вход и получает CSRF-токен из HTML. По умолчанию учётные записи чередуются (`alice` ADMIN, `bob` USER); это независимые клиенты, даже при повторном использовании аккаунта. `scenario.groovy` — JSR223 Sampler с Java HttpClient; CyclicBarrier синхронизирует отправку запросов. Все сценарии читают итоговые данные через REST; интеграционные тесты дополнительно читают PostgreSQL через реальные репозитории. Успешные HTTP-ответы без проверки состояния недостаточны.

| Сценарий | Проверяемый инвариант |
|---|---|
| create_distinct | Все разные Person созданы |
| create_identity | Один профиль при одинаковых признаках и разных координатах |
| create_space | Один Person на запрещённой для совместного размещения точке |
| location_unique | Одна одноимённая Location в секторе |
| update_same | Один успешный update с общей версией, итоговая версия увеличилась |
| delete_same | Объект удалён, повторный DELETE идемпотентен |
| update_delete | Объект удалён, не восстановлен запоздавшим update |
| import_distinct | Все корректные файлы добавлены целиком |
| import_rollback | Дубликат второй записи откатывает первую и созданную локацию |
| import_validation | Невалидный рост отклоняет файл |
| import_same | Ровно один импорт, одна локация, две записи |
| import_vs_create | Только одна из конкурирующих операций; импорт не частичный |
| reassign_locations | Из двух конкурентных переносов разрешён только один |
| history_roles | USER видит собственные операции, ADMIN видит все, счётчики корректны |

При высоком числе потоков конечный лимит retries может привести к отказу корректной операции даже без логического дубля. Это отражается в метриках и не равносильно нарушению уникальности. Тесты `create_distinct`, `import_distinct` сигнализируют о таких отказах отдельно. Ожидаемые 409/422/404 не автоматически считаются ошибками HTTP-сэмпла; проверка допустимости и фактического состояния выполняется в verify. `ASSERTION` в JTL — ошибка теста.

## Быстрый запуск на Windows

Установить JDK 21, Gradle, Docker Desktop, Apache JMeter 5.6.x (или совместимую версию), Python 3.10+. Добавить Gradle и JMeter `bin` в PATH. Из корня проекта:

```powershell
java -version
gradle -v
jmeter -v
docker compose version
python jmeter/run_experiments.py --threads 2 --rounds 1
```

Скрипт собирает JAR, поднимает **отдельный** тестовый PostgreSQL на порту 55432 (`orbis_lab2_test`), запускает Orbis на 18081, выполняет JMeter, останавливает Orbis. Перед каждым прогоном удаляет тома **только проекта `orbis-lab2-tests`**, чтобы уровни изоляции сравнивались с одинаковым исходным состоянием. Не используйте этот проект для хранения полезных данных. Основной PostgreSQL и Helios не затрагиваются. После последнего прогона тестовая БД оставляется для проверки.

Полный эксперимент (требует времени и ресурсов):

```powershell
python jmeter/run_experiments.py --threads 2 10 50 100 --rounds 3 --levels READ_COMMITTED REPEATABLE_READ SERIALIZABLE READ_COMMITTED_LOCKED
```

Для демонстрации гонки достаточно повторять 2-поточные прогоны. Контролируемый тест с барьером *между* проверкой и вставкой ниже обеспечивает более строгий эксперимент, поскольку синхронная отправка HTTP-запросов сама по себе не гарантирует совпадение DB-транзакций.

## Ручной запуск JMeter

```powershell
docker compose -p orbis-lab2-tests -f jmeter/compose.yaml up -d --wait
gradle clean test bootJar
$env:SPRING_PROFILES_ACTIVE = 'local'
$env:DB_URL = 'jdbc:postgresql://127.0.0.1:55432/orbis_lab2_test'
$env:DB_USER = 'orbis_test'
$env:DB_PASSWORD = 'orbis_test_only'
$env:DB_SCHEMA = 'public'
$env:PORT = '18081'
$env:ORBIS_ISOLATION = 'SERIALIZABLE'
java -jar build/libs/orbis.jar
```

В другом PowerShell из корня проекта:

```powershell
jmeter -n -t jmeter/orbis-concurrency.jmx -l jmeter/manual.jtl -JbaseUrl=http://127.0.0.1:18081 -Jthreads=2 -JscriptDir=jmeter
```

Либо открыть JMX в GUI, установить `baseUrl`, `threads` и `scriptDir` через `-J` при запуске JMeter. Не запускайте нагрузку на кафедральном сервере без разрешения. При повторном запуске генерируются уникальные имена и координаты; для объективного сравнения используйте автоматический runner.

## Реальные PostgreSQL-интеграционные тесты

Отдельная БД должна быть запущена; Orbis и JMeter при этом не запускать.

```powershell
docker compose -p orbis-lab2-tests -f jmeter/compose.yaml up -d --wait
$env:ORBIS_TEST_DB_URL = 'jdbc:postgresql://127.0.0.1:55432/orbis_lab2_test'
$env:ORBIS_TEST_DB_USER = 'orbis_test'
$env:ORBIS_TEST_DB_PASSWORD = 'orbis_test_only'
gradle test --tests '*Lab2PostgresIntegrationTest' --rerun-tasks
Remove-Item Env:ORBIS_TEST_DB_URL
```

В controlled write skew test обе транзакции читают одинаковое множество перед вставкой. При READ_COMMITTED / REPEATABLE_READ ожидаются две вставки, при SERIALIZABLE одна и SQLSTATE 40001 у другой. Это ожидаемое поведение, которое нужно подтвердить запуском. Тест удаляет свои экспериментальные дубли после каждого уровня. Остальные тесты оставляют записи с уникальным тестовым префиксом. Условие запуска теста запрещает случайно указать Helios.

## Результаты и обоснование

Runner формирует каталог `jmeter/results/<timestamp>/`: JTL, HTML JMeter report, лог приложения и JMeter, `scenario-summary.csv`, `run-summary.csv`. Метрики: число запросов, HTTP-коды, среднее, p95/p99, throughput, итог проверок, SQLSTATE-конфликты и исчерпанные повторы. Время `action` включает ожидание барьера и HTTP/десериализацию JSR223; это не чистая DB latency. Для переподсчёта: `python jmeter/summarize.py jmeter/results/<timestamp>`.

Заполните таблицу **только фактическими результатами**:

| Режим | Потоки | Нарушения инвариантов | SQLSTATE-конфликты | p95 | Throughput |
|---|---:|---:|---:|---:|---:|
| READ_COMMITTED | — | — | — | — | — |
| REPEATABLE_READ | — | — | — | — | — |
| SERIALIZABLE | — | — | — | — | — |
| READ_COMMITTED_LOCKED | — | — | — | — | — |

В поставке нет выдуманных результатов; среда подготовки не содержала Gradle/JMeter/PostgreSQL. Теоретический выбор SERIALIZABLE описан в `docs/LAB2.md`. После запуска сравните фактические инварианты и производительность, оформите окончательное обоснование в отчёте. Если baseline не воспроизвёл гонку, увеличьте число повторов; controlled write skew test изолирует именно механизм изоляции.
