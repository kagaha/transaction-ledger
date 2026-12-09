# Transaction Ledger API

[![CI](https://github.com/kagaha/transaction-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/kagaha/transaction-ledger/actions/workflows/ci.yml)

## 1. Overview

The Transaction Ledger API is a RESTful backend application built using Spring Boot. It manages bank accounts, records credit and debit transactions, retrieves transaction history, and supports transfers between accounts.

The application uses MySQL for persistent storage, Spring Data JPA for database operations, and Flyway for database schema migrations. Balance-changing operations are safe under concurrent use (row-level locking) and safe to retry (idempotent by `referenceId`).

## 2. Technologies Used

- **Java:** 21
- **Spring Boot:** 4.1.2
- **Build Tool:** Maven
- **Database:** MySQL
- **ORM:** Spring Data JPA / Hibernate
- **Database Migrations:** Flyway
- **Validation:** Jakarta Bean Validation
- **API Style:** REST
- **API Documentation:** Springdoc OpenAPI (Swagger UI)
- **Testing:** JUnit 5, Mockito, AssertJ, Spring MockMvc, Testcontainers (MySQL)

## 3. Prerequisites

Install the following software before running the application:

- Java Development Kit (JDK) 21
- MySQL Server
- Maven, or use the Maven Wrapper included in the project
- Git, if cloning the repository
- Docker, **only to run the integration tests** (the tests start a temporary MySQL container; no local database is needed for them)

Verify your Java installation:

```bash
java -version
```

Verify your Maven installation, if Maven is installed separately:

```bash
mvn -version
```

## 4. Clone the Repository

Clone the project repository and navigate to the project directory.

```bash
git clone https://github.com/kagaha/transaction-ledger.git
cd transaction-ledger
```

## 5. Database Setup

### Step 1: Start MySQL

Ensure that your local MySQL server is running.

### Step 2: Create the Database

Log in to MySQL using your local MySQL credentials and execute:

```sql
CREATE DATABASE transactiondb;
```

The database name must match the datasource URL in `src/main/resources/application.yaml`. If you use a different name, create that database instead and update the URL.

### Step 3: Provide Database Credentials

Credentials are **not** stored in the repository. `application.yaml` reads them from environment variables:

| Variable | Required | Default | Description |
|---|---|---|---|
| `DB_USERNAME` | No | `root` | MySQL username |
| `DB_PASSWORD` | **Yes** | none | MySQL password |

Set them in the same terminal before starting the application.

Windows (PowerShell):

```powershell
$env:DB_USERNAME = "your_mysql_username"
$env:DB_PASSWORD = "your_mysql_password"
```

Linux or macOS:

```bash
export DB_USERNAME=your_mysql_username
export DB_PASSWORD=your_mysql_password
```

If you start the application from an IDE, add the same variables to the run configuration.

**Note:** Never commit real database passwords or other sensitive credentials to the repository.

Hibernate is configured with `ddl-auto: validate`: on startup it checks that the entities match the tables created by Flyway, and the application refuses to start if they do not.

## 6. Run the Application

Make sure MySQL is running and the environment variables from the previous step are set.

### Option 1: Using Maven

```bash
mvn spring-boot:run
```

### Option 2: Using Maven Wrapper

On Windows:

```bat
mvnw.cmd spring-boot:run
```

On Linux or macOS:

```bash
./mvnw -pl ledger-service spring-boot:run
```

Flyway applies the database migrations when the application starts, provided the database connection succeeds.

Once the application starts successfully, the API is available at:

`http://localhost:8080`

## 7. API Endpoints

The application exposes the following six endpoints.

| #   | Method | Endpoint                             | Description                            |
| --- | ------ | ------------------------------------ | -------------------------------------- |
| 1   | POST   | `/api/v1/accounts`                   | Create an account                      |
| 2   | GET    | `/api/v1/accounts/{id}`              | Retrieve account details               |
| 3   | GET    | `/api/v1/accounts/{id}/balance`      | Retrieve the current account balance   |
| 4   | POST   | `/api/v1/accounts/{id}/transactions` | Create a credit or debit transaction   |
| 5   | GET    | `/api/v1/accounts/{id}/transactions` | Retrieve paginated transaction history |
| 6   | POST   | `/api/v1/transfer`                   | Transfer money between two accounts    |

For complete request examples, response formats, query parameters, and error responses, refer to [API Contracts](docs/API_CONTRACTS.md).

## 8. API Documentation (Swagger UI)

The application integrates Swagger UI using Springdoc OpenAPI to provide interactive API documentation.

Swagger UI allows users to explore the available API endpoints, view request and response structures, and execute API requests directly from the browser.

Once the application is running, access Swagger UI using:

**Swagger UI:** http://localhost:8080/swagger-ui.html

**OpenAPI Specification:** http://localhost:8080/v3/api-docs

## 9. Key Features

### Account Management

- Create accounts with automatically generated account IDs.
- Retrieve account details.
- Retrieve the current balance of an account.
- Initialize new accounts with a zero balance.

### Transaction Management

- Create credit and debit transactions.
- Validate transaction amounts.
- Prevent debit transactions when the available balance is insufficient.
- Record the balance after each transaction.
- Idempotent by `referenceId`: a retry of an identical request returns the original result, and a conflicting request is rejected (see section 10).

### Transaction History

- Retrieve transaction history for a specific account.
- Filter transactions by type: `CREDIT` or `DEBIT`.
- Support zero-based pagination.
- Configure page size, with a maximum of 100 transactions per page.

### Money Transfers

- Transfer funds between two existing accounts.
- Create a debit entry for the sender and a credit entry for the receiver.
- Update both account balances within a single database transaction.
- Lock accounts in ascending ID order to reduce the risk of deadlocks.
- Roll back the transfer if an operation fails within the transaction.
- Idempotent by `referenceId`, in the same way as transactions.

### Concurrency Safety

- Accounts are locked with pessimistic write locks before their balance is read, for both transactions and transfers, so concurrent requests cannot overdraw an account or lose an update.
- Database constraints act as a second line of defence: `CHECK (balance >= 0)`, `CHECK (amount > 0)`, and a unique `(account_id, reference_id)` pair.

## 10. Idempotent Requests and Retries

Clients may safely retry `POST /api/v1/accounts/{id}/transactions` and `POST /api/v1/transfer` (for example after a network timeout) by sending the request again with the **same `referenceId`**.

| Situation | Result |
|---|---|
| The `referenceId` has not been used before | The request is processed normally |
| Same `referenceId` and an **identical** request | The **original result** is returned with the original status (`201 Created`). No money moves again. |
| Same `referenceId` but a **different** request | `409 Conflict` |
| An earlier attempt with this `referenceId` **failed** (for example insufficient funds) | Nothing was saved, so the retry is processed normally |

See [API Contracts](docs/API_CONTRACTS.md) for what counts as an identical request, and [Assumptions](docs/ASSUMPTIONS.md) for the details.

## 11. Database Migrations

Flyway manages database schema changes using migration scripts stored in:

`src/main/resources/db/migration/`

Ensure that the configured MySQL user has sufficient permissions to create or modify the required tables.

## 12. Error Handling

The application returns a structured error response (`timestamp`, `status`, `error`, `message`) produced by a central exception handler.

| Situation | HTTP status |
|---|---|
| Invalid request data, malformed JSON, unsupported fields | `400 Bad Request` |
| Invalid pagination parameters or transaction type | `400 Bad Request` |
| Transfer with identical source and destination account | `400 Bad Request` |
| Account not found | `404 Not Found` |
| `referenceId` already used by a different request | `409 Conflict` |
| Insufficient funds | `422 Unprocessable Entity` |

Refer to the [API Contracts](docs/API_CONTRACTS.md) document for response examples.

## 13. Testing

Run all tests from the project root (Docker must be running):

```bash
./mvnw test
```

On Windows: `mvnw.cmd test`.

| Layer | What it covers | Database |
|---|---|---|
| **Unit tests** (`service` package) | Business rules in `AccountService`, `TransactionService` and `TransferService`: balance math, validation, lock order, duplicate and idempotent-retry handling | None (Mockito mocks) |
| **Web-layer tests** (`controller` package) | Request validation, JSON responses and HTTP status codes for every endpoint, including the exception handler | None (`@WebMvcTest`) |
| **Integration tests** (`integration` package) | The full application against a real MySQL started by Testcontainers, with Flyway migrations applied | Real MySQL in Docker |
| **Concurrency tests** | Many threads calling the services at once: no deadlocks, no overdrafts, no lost updates, and a consistent ledger afterwards | Real MySQL in Docker |
| **Idempotency tests** | Retries with the same `referenceId` replay the original result, and conflicting requests are rejected | Real MySQL in Docker |

Run a single test class, for example:

```bash
./mvnw test -Dtest=ConcurrencyIntegrationTest
```

Integration tests do not use your local MySQL or your `DB_PASSWORD`; each run starts a clean, temporary database container and removes it afterwards.

## 14. Assumptions

The application follows defined business rules for account creation, transaction processing, reference validation, idempotent retries, pagination, and money transfers.

See [Assumptions](docs/ASSUMPTIONS.md) for the detailed business rules and implementation assumptions.

## 15. Stopping the Application

Stop the Spring Boot application by pressing `Ctrl+C` in the terminal where it is running.

Stop MySQL separately if you no longer need it.

## 16. Repository Contents

1. **Source Code** (`src/main`): the Spring Boot application.
2. **Tests** (`src/test`): unit, web-layer, integration, concurrency and idempotency tests.
3. **README**: project overview, prerequisites, setup and testing instructions.
4. **API Contracts** (`docs/API_CONTRACTS.md`): endpoint definitions, request and response examples, and error handling.
5. **Assumptions** (`docs/ASSUMPTIONS.md`): business rules and implementation assumptions.