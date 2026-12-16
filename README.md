# Поликлиника · Лабораторная работа № 2

Гарипов Даниил Максимович, РИМ-250950

REST API поликлиники на Java 21, Spring Boot 3.5.16, Spring Data JPA (Hibernate), PostgreSQL 17 и Redis 7.4.7. В работе выполнены все пять пунктов. Сущности, схема данных и репозитории сохранены из ДЗ 1.

PostgreSQL хранит исходные данные. Redis ускоряет чтение справочника отделений и рейтинга врачей. Потеря временных счётчиков только открывает новое окно лимита. Пример из лекции — [jobs-demo](https://github.com/lebnikola/lecture-11).

## 1. Запуск

В каталоге с `docker-compose.yml` выполните команду. Нужен Docker с Compose v2. При первой сборке необходим доступ к Docker Hub и Maven Central.

```bash
docker compose up -d
```

Compose запускает PostgreSQL и Redis. После успешных проверок готовности обоих сервисов запускается приложение. Дождитесь строки `Started ClinicApplication` в журнале.

```bash
docker compose ps
docker compose logs -f app
```

Нажмите Ctrl+C для выхода из просмотра журнала. После изменения исходников используйте `docker compose up -d --build`. Остановка командой `docker compose down` сохраняет том PostgreSQL `clinic_data`.

| Сервис | Адрес на компьютере |
|---|---|
| REST API | `http://localhost:8080/api` (внешний порт можно изменить через `APP_PORT`) |
| PostgreSQL | `localhost:5432`, база, пользователь и пароль — `clinic` |
| Redis | `127.0.0.1:6379`, база 0 |

Для локальной разработки с JDK 21 можно запустить в Docker только базы, а затем запустить приложение одной командой через Maven Wrapper.

```bash
docker compose up -d --wait postgres redis
./mvnw spring-boot:run
```

Выберите один вариант запуска. При локальном запуске журнал виден в терминале Maven. В Windows используйте `mvnw.cmd`.

## 2. Справочник отделений с TTL 60 секунд

Для демонстрации нужны Bash, curl и jq. Выполните блоки разделов 2–4 по порядку в одном терминале. Команды создают новые тестовые записи и используют ID из ответов API. Примеры вывода приведены для пустой базы. На заполненной базе ID и места врачей могут отличаться.

Создайте отделение. Функция `redis` вызывает `redis-cli` внутри контейнера Redis.

```bash
API=http://localhost:${APP_PORT:-8080}/api
redis() { docker compose exec -T redis redis-cli --raw "$@"; }
post() { curl -fsS -H 'Content-Type: application/json' -d "$2" "$API/$1"; }
run=$(date +%s)
name="Терапия-$run"
dep=$(post departments "{\"name\":\"$name\",\"floor\":2}" | jq -er .id)
echo "Отделение $dep"
```

Дважды прочитайте список за одну минуту. В ключе `departments::all` хранится JSON-массив DTO `DepartmentResponse`. GET отдельного отделения по ID кэш не использует.

```bash
curl -fsS "$API/departments" | jq
curl -fsS "$API/departments" | jq
redis --scan --pattern 'departments::*'
redis GET departments::all
redis TTL departments::all
```

Измените этаж и проверьте, что `EXISTS` вернул 0. Следующий GET перечитает справочник из PostgreSQL и запишет его в Redis с новым TTL.

```bash
curl -fsS -X PUT -H 'Content-Type: application/json' \
  -d "{\"name\":\"$name\",\"floor\":3}" "$API/departments/$dep" | jq
redis EXISTS departments::all
curl -fsS "$API/departments" | jq
redis TTL departments::all
```

Для просмотра запросов Hibernate и решений Spring Cache выполните команду.

```bash
docker compose logs app | grep -E 'cache entry|Cache entry|Invalidating cache key|from departments|update departments'
```

В выдержке из журнала запросы подписаны вручную, префиксы логгера и длинные сигнатуры методов убраны. Запрос с `where d1_0.id=?` загружает отделение для PUT.

```text
GET /api/departments
No cache entry for key 'all' in cache(s) [departments]
Hibernate: select d1_0.id,d1_0.description,d1_0.floor,d1_0.name from departments d1_0
Creating cache entry for key 'all' in cache(s) [departments]

GET /api/departments
Cache entry for key 'all' found in cache(s) [departments]

PUT /api/departments/1
Hibernate: select d1_0.id,d1_0.description,d1_0.floor,d1_0.name from departments d1_0 where d1_0.id=?
Hibernate: update departments set description=?,floor=?,name=? where id=?
Invalidating cache key [all] ...

GET /api/departments
No cache entry for key 'all' in cache(s) [departments]
Hibernate: select d1_0.id,d1_0.description,d1_0.floor,d1_0.name from departments d1_0
```

В том же прогоне `redis-cli` показал следующие данные. Значение TTL зависит от времени между командами.

```text
SCAN → departments::all
GET  → [{"id":1,"name":"Терапия-1797419517","floor":2,"description":null}]
TTL  → 59
EXISTS после PUT → 0
TTL после нового GET → 60
```

## 3. Лимит записи на приём

Для каждого врача разрешены три запроса на создание приёма за 60 секунд с первой попытки. Время самого приёма на лимит не влияет. После проверки врача и пациента `StringRedisTemplate` запускает атомарный Lua-скрипт с командами `SET appointments:limit:<id> 0 NX EX 60` и `INCR`. Повторные запросы не продлевают окно. Отклонённая попытка увеличивает счётчик, но приём в PostgreSQL не создаётся.

Создайте двух врачей и пациента.

```bash
doctor() {
  post doctors "{\"firstName\":\"$1\",\"lastName\":\"$2\",\"specialization\":\"Терапевт\",
    \"experienceYears\":5,\"departmentId\":$dep}" | jq -er .id
}
a=$(doctor Анна Ким)
b=$(doctor Иван Орлов)
patient=$(post patients "{\"firstName\":\"Вера\",\"lastName\":\"Лукина\",
  \"birthDate\":\"1990-05-07\",\"phone\":\"+7$run\"}" | jq -er .id)
echo "Врачи $a и $b, пациент $patient"
```

Отправьте четыре запроса для первого врача и один для второго.

```bash
book() {
  curl -sS -w '\nHTTP %{http_code}\n' -H 'Content-Type: application/json' \
    -d "{\"doctorId\":$1,\"patientId\":$patient,\"status\":\"SCHEDULED\",
         \"appointmentDate\":\"2030-10-12T$2:00:00\"}" "$API/appointments"
}
for hour in 10 11 12 13; do book "$a" "$hour"; done
redis GET "appointments:limit:$a"
redis TTL "appointments:limit:$a"
book "$b" 14
```

Результат проверки с врачами 2 и 3 и пациентом 4 приведён в порядке вызовов.

```text
POST /api/appointments (врач 2) → HTTP 201, 201, 201, 429
{"error":"К врачу с ID 2 можно записаться не более 3 раз за 60 секунд. Повторите запрос через минуту."}
GET appointments:limit:2 → 4
TTL appointments:limit:2 → 59
POST /api/appointments (врач 3) → HTTP 201
```

После истечения TTL команда `redis TTL "appointments:limit:$a"` вернёт -2. Новый запрос откроет следующее окно. При дополнительной проверке десять одновременных запросов к одному врачу в новом окне дали три ответа HTTP 201 и семь HTTP 429.

## 4. Рейтинг врачей

Балл равен числу записей в `appointments` для врача. Учитываются все статусы, поэтому смена статуса балл не меняет. Врач без приёмов получает 0. После коммита создания или удаления приёма сервис запрашивает актуальное количество в PostgreSQL и выполняет `ZADD`. При удалении врача выполняется `ZREM`.

Sorted Set `doctors:appointments` содержит только ID врача и балл. Для топа имена загружаются из PostgreSQL одним вызовом `findAllById`. При равных баллах Redis располагает строковые ID в обратном лексикографическом порядке. В REST места начинаются с 1, в Redis с 0.

```bash
curl -fsS "$API/doctors/ranking?limit=2" | jq
curl -fsS "$API/doctors/$a/rank" | jq
redis ZREVRANGE doctors:appointments 0 1 WITHSCORES
redis ZREVRANK doctors:appointments "$a"
```

Пример ответа топ-2. Запрос `GET /api/doctors/2/rank` возвращает первый объект отдельно.

```json
[
  {"rank":1,"doctorId":2,"firstName":"Анна","lastName":"Ким","appointments":3},
  {"rank":2,"doctorId":3,"firstName":"Иван","lastName":"Орлов","appointments":1}
]
```

```text
ZREVRANGE doctors:appointments 0 1 WITHSCORES → 2, 3, 3, 1
ZREVRANK doctors:appointments 2 → 0
```

### Восстановление из PostgreSQL

При старте приложение заново собирает рейтинг через `LEFT JOIN` и `COUNT(a.id)`. Если ключ исчез во время работы, первый запрос рейтинга или изменение данных тоже запускает пересборку. Для проверки достаточно удалить один ключ в учебной базе Redis.

```bash
redis DEL doctors:appointments
curl -fsS "$API/doctors/$b/rank" | jq
redis ZREVRANGE doctors:appointments 0 1 WITHSCORES
docker compose exec -T postgres psql -U clinic -d clinic -c \
  "SELECT d.id, COUNT(a.id) FROM doctors d LEFT JOIN appointments a ON a.doctor_id=d.id GROUP BY d.id ORDER BY 2 DESC;"
```

После удаления ключа запрос места второго врача снова вернул место 2 и один приём. Восстановленные пары (ID, балл) совпали с SQL — (2, 3) и (3, 1).

Можно проверить и запуск без ключа. После старта дождитесь готовности приложения и выполните `ZREVRANGE` до первого обращения к REST.

```bash
docker compose stop app
redis DEL doctors:appointments
docker compose up -d
docker compose logs -f app
# После запуска нажмите Ctrl+C
redis ZREVRANGE doctors:appointments 0 1 WITHSCORES
```

При проверке после перезапуска, ещё до первого GET, Redis вернул те же пары (2, 3) и (3, 1).

## 5. Таблица самопроверки

| Пункт задания | Класс или метод | Что проверить |
|---|---|---|
| 1. Подключение | `ClinicApplication.main`, `CacheConfig.departmentCache`, `docker-compose.yml`, `application.yml` | `docker compose ps`, `docker compose exec redis redis-cli PING` |
| 2. Кэш DTO, TTL 60 с | `DepartmentService.getAll` с `@Cacheable`, `CacheConfig.departmentCache` | Два GET, один SELECT, `TTL departments::all` |
| 2. Сброс кэша | `DepartmentService.create`, `update`, `delete` с `@CacheEvict` | После PUT ключ исчезает, следующий GET выполняет SELECT |
| 3. Лимит | `AppointmentService.create`, `AppointmentRateLimiter.check`, `GlobalExceptionHandler.handleAppointmentLimit` | Четвёртый POST возвращает 429, GET и TTL счётчика |
| 4. Изменение балла | `AppointmentService.create/delete`, `DoctorService.create/delete`, `DoctorRankingService.refresh` | `ZADD` и `ZREM` после коммита |
| 4. Топ и место | `DoctorController.top/rank`, `DoctorRankingService.top/rank` | REST, `ZREVRANGE … WITHSCORES` и `ZREVRANK` |
| 4. Восстановление | `DoctorRankingService.rebuild`, `rebuildIfMissing` | Удалить ключ, сравнить восстановленный рейтинг с SQL |
| 5. Демонстрация | `ClinicApplicationTests.cachesDepartmentDtosAndEvictsOnEveryWrite`, `limitsEachDoctorAndRestoresCommittedScores` | Команды разделов 2–4 и интеграционные тесты |

Для тестов нужны JDK 21 и обе базы из Compose. Тесты пересоздают таблицы в отдельной схеме `clinic_lab2_test` и используют базу Redis 15. Эти области должны быть выделены для тестов.

```bash
docker compose up -d --wait postgres redis
./mvnw test
```

## Модель данных

В проекте реализованы пять сущностей.

| Сущность | Назначение |
|---|---|
| Department | Отделение поликлиники |
| Doctor | Врач |
| Patient | Пациент |
| MedicalRecord | Медицинская карта пациента |
| Appointment | Приём пациента врачом |

### Связи между сущностями

- **Department — Doctor (1:N).** Одно отделение может содержать нескольких врачей. Владеющая сторона — `Doctor`, обратная — `Department`.
- **Doctor — Patient (N:M).** Связь реализована через промежуточную сущность `Appointment`, содержащую дату приёма, диагноз, примечания и статус.
- **Patient — MedicalRecord (1:1).** У пациента может быть одна медицинская карта.

## REST API

Все запросы выполняются относительно `http://localhost:8080`.

### Отделения

| Метод | Endpoint | Описание |
|---|---|---|
| GET | `/api/departments` | Получить все отделения |
| GET | `/api/departments/{id}` | Получить отделение |
| POST | `/api/departments` | Создать отделение |
| PUT | `/api/departments/{id}` | Обновить отделение |
| DELETE | `/api/departments/{id}` | Удалить отделение |

Пример тела запроса на создание

```json
{
  "name": "Терапевтическое",
  "floor": 2,
  "description": "Терапевтическое отделение"
}
```

### Врачи

| Метод | Endpoint | Описание |
|---|---|---|
| GET | `/api/doctors` | Получить всех врачей |
| GET | `/api/doctors/ranking?limit=10` | Топ врачей по числу приёмов. Лимит положительный, по умолчанию 10 |
| GET | `/api/doctors/{id}/rank` | Место врача и количество приёмов |
| GET | `/api/doctors/{id}` | Получить врача |
| GET | `/api/doctors/department/{departmentId}` | Получить всех врачей отделения |
| POST | `/api/doctors` | Создать врача |
| PUT | `/api/doctors/{id}/department?departmentId=1` | Перевести врача в другое отделение |
| DELETE | `/api/doctors/{id}` | Удалить врача |

Пример тела запроса на создание

```json
{
  "firstName": "Иван",
  "lastName": "Иванов",
  "specialization": "Терапевт",
  "experienceYears": 5,
  "departmentId": 1
}
```

### Пациенты

| Метод | Endpoint | Описание |
|---|---|---|
| GET | `/api/patients` | Получить всех пациентов |
| GET | `/api/patients/{id}` | Получить пациента |
| GET | `/api/patients/search?lastName=Иванов` | Поиск по фамилии |
| GET | `/api/patients/phone/{phone}` | Поиск по телефону |
| POST | `/api/patients` | Создать пациента |
| DELETE | `/api/patients/{id}` | Удалить пациента |

Пример тела запроса на создание

```json
{
  "firstName": "Пётр",
  "lastName": "Петров",
  "birthDate": "2000-05-15",
  "phone": "+79991234567"
}
```

### Медицинские карты

| Метод | Endpoint | Описание |
|---|---|---|
| GET | `/api/medical-records/{id}` | Получить медицинскую карту |
| GET | `/api/medical-records/number/{number}` | Получить карту по номеру |
| GET | `/api/medical-records/patient/{patientId}` | Получить карту пациента |
| POST | `/api/medical-records` | Создать медицинскую карту |
| PUT | `/api/medical-records/{id}` | Обновить медицинскую карту |
| DELETE | `/api/medical-records/{id}` | Удалить медицинскую карту |

Пример тела запроса на создание

```json
{
  "number": "MC-001",
  "medicalHistory": "Первичный осмотр",
  "patientId": 1
}
```

### Приёмы

| Метод | Endpoint | Описание |
|---|---|---|
| GET | `/api/appointments` | Получить все приёмы |
| GET | `/api/appointments/{id}` | Получить приём с данными врача и пациента |
| GET | `/api/appointments/search` | Поиск приёмов с фильтрацией |
| POST | `/api/appointments` | Создать приём |
| PATCH | `/api/appointments/{id}/status?status=COMPLETED` | Изменить статус приёма |
| DELETE | `/api/appointments/{id}` | Удалить приём |

Пример тела запроса на создание

```json
{
  "appointmentDate": "2026-11-25T14:30:00",
  "diagnosis": "ОРВИ",
  "notes": "Повторный осмотр через неделю",
  "status": "SCHEDULED",
  "doctorId": 1,
  "patientId": 1
}
```

Поиск приёмов поддерживает три необязательных параметра.

- `patientId` — идентификатор пациента;
- `doctorId` — идентификатор врача;
- `status` — статус приёма.

Пример поиска по врачу и статусу

```http
GET /api/appointments/search?doctorId=1&status=SCHEDULED
```

Параметры можно комбинировать или передавать по отдельности.

## Самопроверка ДЗ 1

| Пункт задания | Реализация |
|---|---|
| Сущность «Отделение» | `Department` |
| Сущность «Врач» | `Doctor` |
| Сущность «Пациент» | `Patient` |
| Сущность «Медицинская карта» | `MedicalRecord` |
| Сущность «Приём» | `Appointment` |
| Связь 1:N | `Department.doctors`, `Doctor.department` |
| Связь N:M через сущность-связку | `Appointment.doctor`, `Appointment.patient` |
| Связь 1:1 | `Patient.medicalRecord`, `MedicalRecord.patient` |
| JpaRepository для каждой сущности | `DepartmentRepository`, `DoctorRepository`, `PatientRepository`, `MedicalRecordRepository`, `AppointmentRepository` |
| Derived query | `PatientRepository.findByLastNameContainingIgnoreCase()` |
| Native SQL | `PatientRepository.findByPhoneNative()` |
| JPQL | `AppointmentRepository.findByIdWithDetails()` |
| Транзакции на уровне сервисов | `@Transactional` в классах `service` |
| Criteria API | `AppointmentCriteriaRepositoryImpl.findByFilter()` |
| REST API | Классы `controller` |
| DTO | Пакеты `dto/request` и `dto/response` |
| PostgreSQL в Docker | `docker-compose.yml` |

## Дополнительные требования (*)

| Пункт | Реализация |
|---|---|
| Все связи LAZY | `fetch = FetchType.LAZY` в сущностях |
| JOIN FETCH | `AppointmentRepository.findByIdWithDetails()` |
| Точечные каскады PERSIST / MERGE | Связь `Patient.medicalRecord` |
| orphanRemoval | Связь `Patient.medicalRecord` |
| Синхронизация сторон связей | Вспомогательные методы `addDoctor()` и `addAppointment()` |
| SEQUENCE | Генерация ID в `BaseEntity` |
| Оптимистическая блокировка | `Appointment.version` с `@Version` |
| equals/hashCode без коллекций | Реализованы в `BaseEntity` по типу сущности и ID |
| DTO вместо Entity в REST API | Request- и Response DTO |
| open-in-view: false | `application.yml` |
| readOnly = true | На сервисах для методов чтения |
| Таблица самопроверки | Данный раздел README |

## Обработка ошибок

Глобальная обработка ошибок реализована в `GlobalExceptionHandler` с помощью `@RestControllerAdvice`.

| Ситуация | HTTP-статус |
|---|---|
| Сущность не найдена | 404 Not Found |
| Конфликт состояния | 409 Conflict |
| Ошибка валидации входных данных | 400 Bad Request |
| Превышение лимита записи к врачу | 429 Too Many Requests |
