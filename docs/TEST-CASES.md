# Detailed test case report

**102 tests, 219 runs, 0 not passed.** This report describes every test: what it does, why it
exists and what happened. For the overview and how the concurrency requirements are covered, see
[TEST-REPORT.md](TEST-REPORT.md).

| | |
|---|---|
| Date | 25 December 2026 |
| Command | `./mvnw test` (Windows: `mvnw.cmd test`) |
| Environment | macOS, Java 17.0.21, MySQL 8.4.13 |

## How to read this report

- **Functionality** is what the test does, **Purpose** is why it matters, and **Result** is what was
  confirmed. A test passes only if everything listed in its result is true.
- **Runs** is above 1 when a test repeats to catch a race, or runs once for each set of input values.
  `TEST-REPORT.md` counts each set of values as its own test case, which is why it says 110 and this
  report 102. Both add up to 219 runs.
- **Counts such as 8/6/2** mean 8 attempted, 6 sent, 2 failed.
- **The gateway is simulated.** A delivery ID ending in 5 is refused (`REJECTED`), one ending in 7 has
  an I/O error (`IO_ERROR`), and any other is accepted.
- **Dispatch answers:** `PROCESSED` (this call did the work), `BUSY` (a run for this alert is already
  active) and `NO_WORK` (nothing is pending).
- **Alerts in the test data:** 101 has 8 pending deliveries, 102 has 6, 103 has none, and 999 does not
  exist.

## Summary

| Section | Test class | Tests | Runs | Not passed | Time |
|---|---|---|---|---|---|
| 1. Core threading rules | [`DispatchConcurrencyTest`](../src/test/java/warning/service/DispatchConcurrencyTest.java) | 12 | 13 | 0 | 1.13 s |
| 2. Races between callers | [`DispatchRaceTest`](../src/test/java/warning/service/DispatchRaceTest.java) | 10 | 106 | 0 | 0.30 s |
| 3. Load | [`DispatchLoadTest`](../src/test/java/warning/service/DispatchLoadTest.java) | 2 | 2 | 0 | 0.11 s |
| 4. Concurrency in MySQL | [`MySqlConcurrencyTest`](../src/test/java/warning/mysql/MySqlConcurrencyTest.java) | 7 | 20 | 0 | 2.25 s |
| 5. Dispatch and reports in MySQL | [`MySqlDispatchTest`](../src/test/java/warning/mysql/MySqlDispatchTest.java) | 10 | 10 | 0 | 0.33 s |
| 6. HTTP API | [`DeliveryControllerTest`](../src/test/java/warning/web/DeliveryControllerTest.java) | 19 | 19 | 0 | 5.84 s |
| 7. HTTP API when a dispatch fails or overlaps | [`DeliveryControllerFaultTest`](../src/test/java/warning/web/DeliveryControllerFaultTest.java) | 6 | 6 | 0 | 1.15 s |
| 8. HTTP API when the service or database is unavailable | [`ServiceUnavailableTest`](../src/test/java/warning/web/ServiceUnavailableTest.java) | 9 | 9 | 0 | 0.10 s |
| 9. Sign-in and permissions | [`SecurityIntegrationTest`](../src/test/java/warning/security/SecurityIntegrationTest.java) | 9 | 9 | 0 | 1.43 s |
| 10. Cache | [`CachingDeliveryDaoTest`](../src/test/java/warning/dao/CachingDeliveryDaoTest.java) | 7 | 7 | 0 | 0.01 s |
| 11. Request and response objects | [`DtoValidationTest`](../src/test/java/warning/dto/DtoValidationTest.java) | 9 | 16 | 0 | 0.16 s |
| 12. Settings | [`PropertiesTest`](../src/test/java/warning/config/PropertiesTest.java) | 2 | 2 | 0 | under 0.01 s |
| **Total** | | **102** | **219** | **0** | |

## 1. Core threading rules

[`DispatchConcurrencyTest`](../src/test/java/warning/service/DispatchConcurrencyTest.java). How one dispatch behaves while it runs: overlap, the worker limit, `BUSY`, failures, interruption and shutdown. Uses an in-memory store and a gateway whose calls the test can hold open.

### TC-001 `callsOverlapUpToTheLimitAndASecondDispatchIsBusy`

| | |
|---|---|
| **Functionality** | Dispatches alert 101 (8 pending) with every gateway call held open, then clicks dispatch again. Runs once with a worker limit of 4 and once with 2. |
| **Purpose** | Proves the main requirement: calls run in parallel up to the limit, and a second click neither waits nor sends anything. |
| **Result** | **PASS**. Overlap reached exactly the limit and never passed it. The second click got `BUSY` with zero counts while the first was still running. The first run ended `PROCESSED` 8/6/2, each ID was sent once, and a later click got `NO_WORK`. |
| **Runs / time** | 2 / 0.41 s |

### TC-002 `outcomesAreMappedFromTheGatewayAnswer`

| | |
|---|---|
| **Functionality** | Dispatches alert 101 and reads the stored status and error code of deliveries 1003, 1005 and 1007. |
| **Purpose** | Checks that each of the gateway's three answers (accepted, refused, I/O error) is recorded as the right result. |
| **Result** | **PASS**. 1003 is `SENT` with no error code, 1005 is `FAILED` with `REJECTED`, and 1007 is `FAILED` with `IO_ERROR`. |
| **Runs / time** | 1 / under 0.01 s |

### TC-003 `aBatchWhereEveryDeliveryFailsIsStillProcessed`

| | |
|---|---|
| **Functionality** | Dispatches three deliveries that the gateway refuses or fails. |
| **Purpose** | A delivery failure is a normal result, not an application error, even when nothing succeeds. |
| **Result** | **PASS**. `PROCESSED` with 3 attempted, 0 sent, 3 failed. |
| **Runs / time** | 1 / under 0.01 s |

### TC-004 `anotherAlertUsesSpareCapacityWhileOneIsActive`

| | |
|---|---|
| **Functionality** | Holds alert 101's two calls open, then dispatches alert 102 with a limit of 4. |
| **Purpose** | One slow alert must not block another while workers are free. |
| **Result** | **PASS**. Alert 102 finished (2 sent) while alert 101 was still running; 101 then finished normally. |
| **Runs / time** | 1 / under 0.01 s |

### TC-005 `theLimitIsSharedAcrossAlerts`

| | |
|---|---|
| **Functionality** | Dispatches two alerts together with a limit of 2 and every call held open. |
| **Purpose** | The limit applies to the whole service, not to each alert. |
| **Result** | **PASS**. Never more than 2 calls were open in total, and both alerts finished with 3 sent. |
| **Runs / time** | 1 / 0.20 s |

### TC-006 `aFailedWriteReachesTheCallerOnlyAfterEveryTaskFinished`

| | |
|---|---|
| **Functionality** | Makes the save for delivery 1004 fail while other calls are still open, clicks again, then retries. |
| **Purpose** | An unexpected failure must reach the caller, but only when all work is finished, and completed results must be kept. |
| **Result** | **PASS**. The alert stayed `BUSY` until every task ended. The caller then got an error reporting 5 sent and 2 failed. 1004 stayed `PENDING`, and the retry sent only 1004. |
| **Runs / time** | 1 / under 0.01 s |

### TC-007 `anUnexpectedGatewayFailureReachesTheCallerAndLeavesTheRowPending`

| | |
|---|---|
| **Functionality** | The gateway throws a programming error for delivery 1004. |
| **Purpose** | A bug must not be hidden by recording it as an ordinary delivery failure. |
| **Result** | **PASS**. The caller got the original error as the cause, 1003 was saved as `SENT`, and 1004 stayed `PENDING`. |
| **Runs / time** | 1 / under 0.01 s |

### TC-008 `interruptingTheCallerDoesNotAbandonTheBatch`

| | |
|---|---|
| **Functionality** | Interrupts the thread that called dispatch while four calls are open. |
| **Purpose** | Checks the documented interruption policy: finish the batch, then hand the interrupt back. |
| **Result** | **PASS**. The run continued, a second click was `BUSY`, the run ended 8/6/2, and the interrupt flag was set again. |
| **Runs / time** | 1 / 0.20 s |

### TC-009 `closeWaitsForTheActiveRunAndThenRejectsNewWork`

| | |
|---|---|
| **Functionality** | Closes the service during a run, then tries to use it again. |
| **Purpose** | Shutdown must not cut off deliveries that are in progress. |
| **Result** | **PASS**. `close()` waited for the run, which ended 8/6/2. Later dispatch and summary calls were refused, and closing twice was harmless. |
| **Runs / time** | 1 / 0.20 s |

### TC-010 `closeInterruptsWorkersThatOutliveTheShutdownTimeout`

| | |
|---|---|
| **Functionality** | Closes the service with a 100 ms timeout while two calls never finish. |
| **Purpose** | Shutdown must end even if the gateway hangs, without recording false failures. |
| **Result** | **PASS**. The waiting caller was released with an error, queued deliveries were never sent, and all 8 rows stayed `PENDING`. |
| **Runs / time** | 1 / 0.11 s |

### TC-011 `invalidInputIsRejectedBeforeAnyQuery`

| | |
|---|---|
| **Functionality** | Calls the three operations with invalid IDs, an invalid page and null requests. |
| **Purpose** | Invalid input must be stopped before the database is used. |
| **Result** | **PASS**. Every call was rejected and the store received 0 calls. |
| **Runs / time** | 1 / under 0.01 s |

### TC-012 `unknownAndEmptyAlertsAreDifferent`

| | |
|---|---|
| **Functionality** | Uses alert 103 (exists, no deliveries) and alert 999 (does not exist). |
| **Purpose** | "Nothing to do" and "no such alert" must not look the same. |
| **Result** | **PASS**. 103 gave `NO_WORK` and empty reports; 999 gave a not-found error on all three operations. Nothing was sent. |
| **Runs / time** | 1 / under 0.01 s |

## 2. Races between callers

[`DispatchRaceTest`](../src/test/java/warning/service/DispatchRaceTest.java). Many callers released at the same instant, and a second click at each stage of a run. The race tests repeat, because a race may not show up on a single try.

### TC-013 `ofManySimultaneousClicksExactlyOneRunsAndTheRestAreBusy`

| | |
|---|---|
| **Functionality** | Releases 32 callers on alert 101 at the same moment while gateway calls are held open. |
| **Purpose** | Only one of many exactly simultaneous clicks may win. |
| **Result** | **PASS**. Every time: 1 `PROCESSED` (8/6/2), 31 `BUSY`, each ID sent once. |
| **Runs / time** | 20 / 0.03 s |

### TC-014 `clicksRacingAFastRunNeverSendADeliveryTwice`

| | |
|---|---|
| **Functionality** | Releases 16 callers with nothing held, so clicks land before, during and just after a very short run. |
| **Purpose** | Covers the moment a run ends, when a late click could load rows that were just handled. |
| **Result** | **PASS**. Every time: exactly one `PROCESSED`, the others `BUSY` or `NO_WORK`, each ID sent once. |
| **Runs / time** | 50 / 0.04 s |

### TC-015 `manyAlertsClickedTwiceAtOnceStaySeparateAndWithinTheLimit`

| | |
|---|---|
| **Functionality** | Clicks 10 alerts twice each at the same moment, with a limit of 3. |
| **Purpose** | Alerts must not mix their counts or together exceed the limit. |
| **Result** | **PASS**. Every time: one run per alert, each with 3 sent and 1 failed, and never more than 3 calls at once. |
| **Runs / time** | 10 / under 0.01 s |

### TC-016 `aClickWhileTheRowsAreStillLoadingIsBusy`

| | |
|---|---|
| **Functionality** | Stops the first run inside the pending-rows query, then clicks again. |
| **Purpose** | The alert must be reserved before its rows are read; otherwise both clicks would load the same rows. |
| **Result** | **PASS**. The second click got `BUSY`. The first run ended 8/6/2 with each ID sent once. |
| **Runs / time** | 1 / under 0.01 s |

### TC-017 `aClickWhileAResultIsStillBeingWrittenIsBusy`

| | |
|---|---|
| **Functionality** | Lets all 8 calls finish but stops one database write, then clicks again. |
| **Purpose** | A run is finished only when its results are saved, not when its calls are done. |
| **Result** | **PASS**. The run was not reported as finished, the second click got `BUSY`, and the run ended 8/6/2 after the write went through. |
| **Runs / time** | 1 / 0.21 s |

### TC-018 `aFailedLoadReleasesTheGuard`

| | |
|---|---|
| **Functionality** | Makes the pending-rows query fail once, then dispatches again. |
| **Purpose** | A database error must not leave an alert `BUSY` forever. |
| **Result** | **PASS**. The first call failed and sent nothing; the second ended 8/6/2. |
| **Runs / time** | 1 / under 0.01 s |

### TC-019 `workersThatFailTogetherAreAllReported`

| | |
|---|---|
| **Functionality** | Four workers throw an error at the same moment. |
| **Purpose** | No failure may be lost when several happen together. |
| **Result** | **PASS**. The caller got one failure as the cause, with the other three attached to it. |
| **Runs / time** | 1 / under 0.01 s |

### TC-020 `aCallerInterruptedBeforehandStillCompletesTheBatchAndKeepsItsFlag`

| | |
|---|---|
| **Functionality** | Calls dispatch from a thread that is already interrupted. |
| **Purpose** | The interruption policy must also hold when the interrupt came first. |
| **Result** | **PASS**. The batch ended 8/6/2 and the interrupt flag was still set. |
| **Runs / time** | 1 / under 0.01 s |

### TC-021 `closingDuringARushLosesAndRepeatsNothing`

| | |
|---|---|
| **Functionality** | Closes the service just as 8 alerts (40 deliveries) are being dispatched. |
| **Purpose** | Shutdown at a bad moment must not lose or repeat a delivery. |
| **Result** | **PASS**. Every time, each delivery was either sent once and recorded, or not sent and still `PENDING`. |
| **Runs / time** | 20 / 0.01 s |

### TC-022 `workerThreadsAreReusedAndEndWithTheService`

| | |
|---|---|
| **Functionality** | Sends 40 deliveries with a limit of 4 and records which threads did the work. |
| **Purpose** | Shows that a fixed pool is used and that it leaves no threads behind. |
| **Result** | **PASS**. Exactly 4 worker threads were used, never the caller's own, and all had ended after `close()`. |
| **Runs / time** | 1 / under 0.01 s |

## 3. Load

[`DispatchLoadTest`](../src/test/java/warning/service/DispatchLoadTest.java). Larger volumes, in memory.

### TC-023 `aLargeBatchClickedByManyCallersIsSentOnce`

| | |
|---|---|
| **Functionality** | 200 callers click at the same moment on an alert with 5,000 deliveries. |
| **Purpose** | The rules must hold at volume, not only for 8 rows. |
| **Result** | **PASS**. One run: 4,000 sent and 1,000 failed. Each ID was sent once, with never more than 4 calls at once. |
| **Runs / time** | 1 / 0.02 s |

### TC-024 `aLongSeriesOfRunsLeavesNoAlertBusyAndNoExtraThreads`

| | |
|---|---|
| **Functionality** | 20 callers dispatch 2,000 alerts, then every alert is dispatched again. |
| **Purpose** | Looks for slow leaks: an alert left reserved or threads piling up. |
| **Result** | **PASS**. All 2,000 runs completed on the same 4 threads, and every second dispatch gave `NO_WORK`, not `BUSY`. |
| **Runs / time** | 1 / 0.10 s |

## 4. Concurrency in MySQL

[`MySqlConcurrencyTest`](../src/test/java/warning/mysql/MySqlConcurrencyTest.java). What only a real database can show: connections, row locks, competing writers, a second instance, a killed process and a large batch.

### TC-025 `noConnectionIsHeldWhileGatewayCallsAreOpen`

| | |
|---|---|
| **Functionality** | Holds 4 gateway calls open and asks the connection pool how many connections are in use. |
| **Purpose** | The brief requires connections to be released before gateway calls, so slow calls cannot exhaust the pool. |
| **Result** | **PASS**. 0 connections were in use; the run then ended 8/6/2. |
| **Runs / time** | 1 / 0.05 s |

### TC-026 `simultaneousClicksOnTwoAlertsWriteEveryRowOnce`

| | |
|---|---|
| **Functionality** | 20 callers click alerts 101 and 102 at the same moment. |
| **Purpose** | Repeats the race with real transactions and two alerts. |
| **Result** | **PASS**. Every time: 101 gave 8/6/2, 102 gave 6/4/2, 14 calls were made, and every row has an attempt count of 1. |
| **Runs / time** | 5 / 0.18 s |

### TC-027 `ofSeveralWritersOnOneRowExactlyOneWins`

| | |
|---|---|
| **Functionality** | 8 writers try to record different results for delivery 1003 at the same moment. |
| **Purpose** | The `UPDATE` must only change a row that is still `PENDING`, so a result can never be overwritten. |
| **Result** | **PASS**. Every time: one writer succeeded, 7 got an error, and the row held the winner's result. |
| **Runs / time** | 10 / 0.32 s |

### TC-028 `aWriteWaitingForARowLockKeepsTheAlertBusyButNotTheReports`

| | |
|---|---|
| **Functionality** | Another transaction locks row 1003 during a dispatch; the test clicks again and reads the summary. |
| **Purpose** | A slow write must keep the alert reserved without blocking people who only read reports. |
| **Result** | **PASS**. The second click got `BUSY`, the summary still answered, and the run ended 8/6/2 once the lock was released. |
| **Runs / time** | 1 / 0.36 s |

### TC-029 `aLargeBatchIsWrittenOnceWithEveryConnectionReturned`

| | |
|---|---|
| **Functionality** | 50 callers click at the same moment on an alert with 2,000 deliveries in MySQL. |
| **Purpose** | Checks volume with real writes, and looks for connection leaks. |
| **Result** | **PASS**. One run: 1,600 sent and 400 failed. Every row was written once and 0 connections were left in use. |
| **Runs / time** | 1 / 0.82 s |

### TC-030 `afterTheProcessIsKilledSavedResultsStandAndOnlyUnsavedDeliveriesAreSentAgain`

| | |
|---|---|
| **Functionality** | Starts a separate Java process that is killed after the gateway accepts delivery 1006 and before the result is saved, then dispatches again. |
| **Purpose** | Shows what a crash leaves behind. Preventing the repeat is outside the brief. |
| **Result** | **PASS**. 1003 to 1005 kept their results and were not sent again. The next dispatch handled 1006 to 1010 (4 sent, 1 failed). **Delivery 1006 was therefore sent twice**, which is a known limit. |
| **Runs / time** | 1 / 0.46 s |

### TC-031 `withTwoInstancesEachRowIsWrittenOnceAndTheLaterWriterGetsAnError`

| | |
|---|---|
| **Functionality** | Two service instances dispatch alert 101 at the same time against one database. |
| **Purpose** | Documents what happens outside the single instance the brief specifies. |
| **Result** | **PASS**. Each row was written once, and the later instance got an error with zero counts. **Both instances sent all 8 messages**, which is a known limit. |
| **Runs / time** | 1 / 0.06 s |

## 5. Dispatch and reports in MySQL

[`MySqlDispatchTest`](../src/test/java/warning/mysql/MySqlDispatchTest.java). The SQL and the brief's numbers, checked against real data that is reloaded before every test.

### TC-032 `alert101BeforeAndAfterTwoRunsMatchesTheExpectedFile`

| | |
|---|---|
| **Functionality** | Reads the summary, dispatches alert 101 twice, then reads the summary and failures. |
| **Purpose** | Compares the whole scenario from the brief with `expected-101.json`. |
| **Result** | **PASS**. All values matched: 8 pending before, `PROCESSED` 8/6/2, then `NO_WORK`, and a final 10 total, 7 sent, 3 failed, 0 pending. The second run sent nothing. |
| **Runs / time** | 1 / 0.03 s |

### TC-033 `outcomesArePersistedWithErrorCodeAndAttemptCount`

| | |
|---|---|
| **Functionality** | Dispatches alert 101 and reads all ten rows. |
| **Purpose** | The status, error code and attempt count must be stored correctly, and finished rows left alone. |
| **Result** | **PASS**. 6 rows became `SENT`, 1005 `REJECTED` and 1007 `IO_ERROR`, each with an attempt count of 1. Rows 1001 and 1002 were unchanged and not sent. |
| **Runs / time** | 1 / 0.03 s |

### TC-034 `eachDeliveryGoesToTheDestinationOfItsOwnChannel`

| | |
|---|---|
| **Functionality** | Loads the pending rows and checks where deliveries were sent. |
| **Purpose** | An SMS must go to the phone number and an email to the email address. |
| **Result** | **PASS**. Eight rows loaded in ID order, and the sampled SMS and email deliveries went to the right addresses with the alert's message. |
| **Runs / time** | 1 / 0.04 s |

### TC-035 `failuresArePagedInDeliveryIdOrder`

| | |
|---|---|
| **Functionality** | Reads the failures of alert 101 in pages of 2. |
| **Purpose** | Checks paging and its order. |
| **Result** | **PASS**. Page 1 had 1002 and 1005, page 2 had 1007, and page 3 was empty. |
| **Runs / time** | 1 / 0.03 s |

### TC-036 `anInvalidPageIsRejected`

| | |
|---|---|
| **Functionality** | Asks for pages with limit 0, limit 51 and offset -1. |
| **Purpose** | Page limits must be enforced. |
| **Result** | **PASS**. All three were rejected. |
| **Runs / time** | 1 / 0.03 s |

### TC-037 `anUnknownAlertIsADistinctError`

| | |
|---|---|
| **Functionality** | Uses alert 999 in all three operations. |
| **Purpose** | An unknown alert must be an error, not an empty answer. |
| **Result** | **PASS**. All three gave a not-found error and nothing was sent. |
| **Runs / time** | 1 / 0.03 s |

### TC-038 `anEmptyAlertHasNoWorkAndEmptyReports`

| | |
|---|---|
| **Functionality** | Uses alert 103, which has no deliveries. |
| **Purpose** | An alert without deliveries is valid. |
| **Result** | **PASS**. `NO_WORK`, an empty summary, an empty failure list, and nothing sent. |
| **Runs / time** | 1 / 0.04 s |

### TC-039 `alertsStaySeparate`

| | |
|---|---|
| **Functionality** | Dispatches 101, checks 102, then dispatches 102 and checks both failure lists. |
| **Purpose** | Work on one alert must never change another. |
| **Result** | **PASS**. 102 was unchanged by 101's run. It then gave 6/4/2 with failures 2001, 2005 and 2007, and 101 still had its own 3. |
| **Runs / time** | 1 / 0.04 s |

### TC-040 `recordingAnOutcomeRequiresExactlyOnePendingRow`

| | |
|---|---|
| **Functionality** | Records a result for 1003, tries to record another, and tries a delivery that does not exist. |
| **Purpose** | Protects a stored result against being overwritten. |
| **Result** | **PASS**. The first write succeeded, the other two gave errors, and 1003 kept `SENT` with an attempt count of 1. |
| **Runs / time** | 1 / 0.03 s |

### TC-041 `anOverlappingDispatchIsBusyAgainstMySqlAndNothingIsSentTwice`

| | |
|---|---|
| **Functionality** | Repeats the overlapping-click scenario with real rows. |
| **Purpose** | Confirms the in-memory result with a real database. |
| **Result** | **PASS**. The second click got `BUSY`, no row was written while its call was open, the run ended 8/6/2 with 4 calls at once, and every row has an attempt count of 1. |
| **Runs / time** | 1 / 0.04 s |

## 6. HTTP API

[`DeliveryControllerTest`](../src/test/java/warning/web/DeliveryControllerTest.java). Addresses, status codes, JSON, sign-in and unusual input, through the real application and MySQL.

### TC-042 `alert101OverHttpMatchesTheExpectedJsonBeforeAndAfterTwoRuns`

| | |
|---|---|
| **Functionality** | Runs the brief's alert 101 scenario through HTTP requests. |
| **Purpose** | The API must return exactly the expected JSON. |
| **Result** | **PASS**. All five answers were 200 and matched `expected-101.json` exactly. |
| **Runs / time** | 1 / 0.45 s |

### TC-043 `failuresArePagedByLimitAndOffset`

| | |
|---|---|
| **Functionality** | Requests failures with `limit=2` and offsets 0, 2 and 4. |
| **Purpose** | Checks paging through the address parameters. |
| **Result** | **PASS**. 2 rows, then 1, then an empty list. |
| **Runs / time** | 1 / 0.39 s |

### TC-044 `aRequestWithoutValidCredentialsIsRefusedWith401`

| | |
|---|---|
| **Functionality** | Sends a request without sign-in, and a dispatch with a wrong password. |
| **Purpose** | Nobody may use the API without signing in. |
| **Result** | **PASS**. Both got 401, the first with a sign-in header, and nothing was dispatched. |
| **Runs / time** | 1 / 0.12 s |

### TC-045 `aViewerMayReadButADispatchIsRefusedWith403`

| | |
|---|---|
| **Functionality** | A viewer reads both reports and then tries to dispatch. |
| **Purpose** | Viewers have read-only access. |
| **Result** | **PASS**. Both reports gave 200, the dispatch gave 403, and nothing was sent or written. |
| **Runs / time** | 1 / 0.22 s |

### TC-046 `invalidInputIsRefusedWith400`

| | |
|---|---|
| **Functionality** | Sends IDs 0, -1 and `abc`, limits 0 and 51, and offset -1. |
| **Purpose** | Bad input must be the caller's error (400), not a server error. |
| **Result** | **PASS**. All six gave 400, with clear messages where checked, such as "alertId must be positive, got 0". |
| **Runs / time** | 1 / 0.39 s |

### TC-047 `anUnknownAlertIs404AndAnEmptyAlertIsNot`

| | |
|---|---|
| **Functionality** | Uses alerts 999 and 103 in all three operations. |
| **Purpose** | The API must keep "not found" and "empty" apart. |
| **Result** | **PASS**. 999 gave 404 each time; 103 gave 200 with empty lists and `NO_WORK`. |
| **Runs / time** | 1 / 0.39 s |

### TC-048 `dispatchOnlyAnswersToPost`

| | |
|---|---|
| **Functionality** | Sends a GET to the dispatch address. |
| **Purpose** | Opening a link must never send warnings. |
| **Result** | **PASS**. 405, and nothing was dispatched. |
| **Runs / time** | 1 / 0.10 s |

### TC-049 `alertIdsAtTheEdgesOfTheNumberRange`

| | |
|---|---|
| **Functionality** | Uses the smallest and largest possible IDs, one beyond the largest, `101.5` and `101abc`. |
| **Purpose** | Extreme values must give a clean answer, not a crash. |
| **Result** | **PASS**. Valid but unknown IDs gave 404; negative, too large or non-whole values gave 400. |
| **Runs / time** | 1 / 0.50 s |

### TC-050 `pageSizesAtBothEndsOfTheAllowedRange`

| | |
|---|---|
| **Functionality** | Requests limits 1 and 50, offsets 1, 3 and the largest possible, and empty parameters. |
| **Purpose** | The boundary values themselves must work. |
| **Result** | **PASS**. All gave 200 with the right rows. Empty parameters fell back to the defaults. |
| **Runs / time** | 1 / 0.56 s |

### TC-051 `pageValuesThatAreNotUsableNumbersAre400`

| | |
|---|---|
| **Functionality** | Sends `abc`, `2.5`, numbers that are too large, and negatives as limit or offset. |
| **Purpose** | Page values that cannot be used must be explained to the caller. |
| **Result** | **PASS**. All seven gave 400, with the parameter named in each message checked. |
| **Runs / time** | 1 / 0.45 s |

### TC-052 `inputIsCheckedBeforeTheAlertIsLookedUp`

| | |
|---|---|
| **Functionality** | Sends an invalid limit for an unknown alert, and two invalid values together. |
| **Purpose** | Invalid input must be found before the database is asked, and one clear problem reported. |
| **Result** | **PASS**. The limit error came before "not found". With two errors, only the alert ID was reported. |
| **Runs / time** | 1 / 0.16 s |

### TC-053 `anErrorBodyHasExactlyStatusErrorAndMessage`

| | |
|---|---|
| **Functionality** | Compares complete 404 and 400 answers. |
| **Purpose** | Clients rely on a fixed error format. |
| **Result** | **PASS**. Both bodies had exactly `status`, `error` and `message`. |
| **Runs / time** | 1 / 0.17 s |

### TC-054 `addressesThatDoNotExistAre404AndStillNeedASignIn`

| | |
|---|---|
| **Functionality** | Requests five unknown addresses signed in, and three addresses without signing in. |
| **Purpose** | Someone who has not signed in must not learn which addresses exist. |
| **Result** | **PASS**. 404 when signed in, 401 when not. |
| **Runs / time** | 1 / 0.33 s |

### TC-055 `everyOtherMethodIsRefusedWith405AndChangesNothing`

| | |
|---|---|
| **Functionality** | Sends PUT, DELETE and POST to addresses that do not support them. |
| **Purpose** | Unsupported methods must be refused without side effects. |
| **Result** | **PASS**. All five gave 405 and nothing was dispatched. |
| **Runs / time** | 1 / 0.33 s |

### TC-056 `credentialsThatDoNotMatchAnAccountAre401`

| | |
|---|---|
| **Functionality** | Tries seven kinds of bad sign-in: unknown user, another account's password, empty values, broken headers and a token. |
| **Purpose** | Malformed sign-in data must be refused, not cause an error. |
| **Result** | **PASS**. All seven gave 401. |
| **Runs / time** | 1 / 0.35 s |

### TC-057 `aViewersDispatchIsRefusedBeforeTheAlertIsLookedUp`

| | |
|---|---|
| **Functionality** | A viewer dispatches alerts 999, 103 and 0. |
| **Purpose** | The role must be checked first, so a refused user learns nothing about which alerts exist. |
| **Result** | **PASS**. 999 and 103 both gave 403. The invalid ID 0 gave 400. |
| **Runs / time** | 1 / 0.22 s |

### TC-058 `noSessionOrCookieIsCreatedAndEveryRequestMustSignInAgain`

| | |
|---|---|
| **Functionality** | Signs in once, then sends a second request without credentials. |
| **Purpose** | The API keeps no login state on the server. |
| **Result** | **PASS**. No cookie or session was created, and the second request got 401. |
| **Runs / time** | 1 / 0.11 s |

### TC-059 `aRequestBodyIsIgnoredTheAlertComesFromTheAddress`

| | |
|---|---|
| **Functionality** | Dispatches 101 with a body naming 102, then with a body that is not JSON. |
| **Purpose** | Only the address may decide which alert is sent. |
| **Result** | **PASS**. 101 was dispatched with 8 attempted, the second request gave `NO_WORK`, and 102 was untouched. |
| **Runs / time** | 1 / 0.28 s |

### TC-060 `alertsStaySeparateOverHttp`

| | |
|---|---|
| **Functionality** | Dispatches 102, then reads 101's summary and 102's failures. |
| **Purpose** | Checks alert separation through the API. |
| **Result** | **PASS**. 102 gave 6/4/2 with 3 failures, and 101 was unchanged. |
| **Runs / time** | 1 / 0.33 s |

## 7. HTTP API when a dispatch fails or overlaps

[`DeliveryControllerFaultTest`](../src/test/java/warning/web/DeliveryControllerFaultTest.java). The gateway is replaced by one that breaks or holds calls on purpose.

### TC-061 `aWorkerFailureIs500WithTheCountsAndKeepsTheCompletedWrites`

| | |
|---|---|
| **Functionality** | The gateway throws an unexpected error for delivery 1006. |
| **Purpose** | The caller must learn that the run failed and how much was completed. |
| **Result** | **PASS**. 500 with "5 sent and 2 failed". The seven completed rows were saved and 1006 stayed `PENDING`. |
| **Runs / time** | 1 / 0.11 s |

### TC-062 `theErrorBodyDoesNotRevealTheCause`

| | |
|---|---|
| **Functionality** | Reads the 500 answer after the same failure. |
| **Purpose** | Internal details must not leak to callers. |
| **Result** | **PASS**. The body had no cause text, exception name or stack trace. |
| **Runs / time** | 1 / 0.11 s |

### TC-063 `afterA500TheAlertIsNotLeftBusyAndARetrySendsOnlyWhatIsStillPending`

| | |
|---|---|
| **Functionality** | Fails once, reads the summary, then retries with a working gateway. |
| **Purpose** | A failed run must be easy to recover from without repeating messages. |
| **Result** | **PASS**. The summary showed 1 pending. The retry sent only 1006, and the next dispatch gave `NO_WORK`. |
| **Runs / time** | 1 / 0.27 s |

### TC-064 `whenEveryCallFailsUnexpectedlyTheAnswerIs500WithZeroCountsAndNothingIsWritten`

| | |
|---|---|
| **Functionality** | Every gateway call throws an unexpected error. |
| **Purpose** | Checks the worst case of a complete gateway fault. |
| **Result** | **PASS**. 500 with zero counts, and all 8 rows stayed `PENDING`. |
| **Runs / time** | 1 / 0.10 s |

### TC-065 `aFailureInOneAlertDoesNotAffectAnother`

| | |
|---|---|
| **Functionality** | 101 fails, then 102 is dispatched. |
| **Purpose** | A fault must stay within its own alert. |
| **Result** | **PASS**. 101 gave 500; 102 gave 200 with 6/4/2. |
| **Runs / time** | 1 / 0.23 s |

### TC-066 `anOverlappingDispatchOverHttpIsBusyWith200AndReportsStillAnswer`

| | |
|---|---|
| **Functionality** | Sends a second dispatch and both report requests while the first dispatch is held open. |
| **Purpose** | A double click in a real client must be answered at once, and reports must keep working. |
| **Result** | **PASS**. The second dispatch got 200 with `BUSY`, both reports answered, the first ended 8/6/2, and each ID was sent once. |
| **Runs / time** | 1 / 0.33 s |

## 8. HTTP API when the service or database is unavailable

[`ServiceUnavailableTest`](../src/test/java/warning/web/ServiceUnavailableTest.java). Uses the real controller, error handler and service, with a data layer the test can break.

### TC-067 `aClosedServiceIs503OnAllThreeOperationsAndTouchesNothing`

| | |
|---|---|
| **Functionality** | Sends all three requests after the service has closed. |
| **Purpose** | During shutdown, callers should be told to try later. |
| **Result** | **PASS**. All three gave 503 "shutting down", with no query and no message sent. |
| **Runs / time** | 1 / under 0.01 s |

### TC-068 `invalidInputIsStill400OnAClosedService`

| | |
|---|---|
| **Functionality** | Sends invalid input to a closed service. |
| **Purpose** | Retrying cannot fix bad input, so it must not be reported as "try later". |
| **Result** | **PASS**. Both requests gave 400. |
| **Runs / time** | 1 / 0.04 s |

### TC-069 `anUnreachableDatabaseIs503OnAllThreeOperations`

| | |
|---|---|
| **Functionality** | Points the data layer at a port where nothing listens. |
| **Purpose** | An outage must be reported as temporary, not as a bug. |
| **Result** | **PASS**. All three gave 503 "database is unavailable", and nothing was sent. |
| **Runs / time** | 1 / under 0.01 s |

### TC-070 `theAnswerForAnUnreachableDatabaseRevealsNoConnectionDetails`

| | |
|---|---|
| **Functionality** | Searches the 503 answer for technical details. |
| **Purpose** | Server addresses and error names must not leak. |
| **Result** | **PASS**. The body contained none of the five terms searched for, such as the address, `jdbc` and `mysql`. |
| **Runs / time** | 1 / under 0.01 s |

### TC-071 `invalidInputIsStill400WhenTheDatabaseIsUnreachable`

| | |
|---|---|
| **Functionality** | Sends invalid input while the database is down. |
| **Purpose** | Input must be checked without needing the database. |
| **Result** | **PASS**. All three gave 400. |
| **Runs / time** | 1 / under 0.01 s |

### TC-072 `aDatabaseLostWhileSavingOutcomesIs503WithTheCountsAndTheAlertIsNotLeftBusy`

| | |
|---|---|
| **Functionality** | The database disappears after the rows are read, so no result can be saved. Tries twice. |
| **Purpose** | The caller must get accurate counts, and the alert must stay usable. |
| **Result** | **PASS**. Both attempts gave 503 with zero counts, neither was `BUSY`, and all rows stayed `PENDING`. |
| **Runs / time** | 1 / under 0.01 s |

### TC-073 `oneLostWriteIs503AndTheOtherOutcomesAreKept`

| | |
|---|---|
| **Functionality** | One of four saves fails, then the database recovers. |
| **Purpose** | A single lost write must not undo the others. |
| **Result** | **PASS**. 503 with "2 sent and 1 failed". The other three results were kept, and the retry sent only the missing one. |
| **Runs / time** | 1 / 0.02 s |

### TC-074 `aDatabaseTimeoutIs503`

| | |
|---|---|
| **Functionality** | Every database call times out. |
| **Purpose** | A timeout is also temporary. |
| **Result** | **PASS**. The summary and the dispatch both gave 503. |
| **Runs / time** | 1 / under 0.01 s |

### TC-075 `aDatabaseErrorThatIsNotAnOutageIsNotReportedAs503`

| | |
|---|---|
| **Functionality** | The database reports a broken constraint. |
| **Purpose** | A real bug must not be disguised as "try later". |
| **Result** | **PASS**. The error was not turned into a 503; it went on to the server as an ordinary failure. |
| **Runs / time** | 1 / under 0.01 s |

## 9. Sign-in and permissions

[`SecurityIntegrationTest`](../src/test/java/warning/security/SecurityIntegrationTest.java). Who may call what on the service itself, without going through HTTP.

### TC-076 `theInjectedServiceIsASecurityProxy`

| | |
|---|---|
| **Functionality** | Checks the service object that Spring hands out. |
| **Purpose** | Permission checks only work if calls pass through Spring's protective wrapper. |
| **Result** | **PASS**. The object is a wrapper of the expected kind. |
| **Runs / time** | 1 / 0.05 s |

### TC-077 `anUnauthenticatedCallerIsRejectedBeforeAnythingHappens`

| | |
|---|---|
| **Functionality** | Calls all three operations without signing in. |
| **Purpose** | The service must protect itself, whoever calls it. |
| **Result** | **PASS**. All three were rejected, and nothing was dispatched. |
| **Runs / time** | 1 / 0.05 s |

### TC-078 `aViewerMayReadReportsButNotDispatch`

| | |
|---|---|
| **Functionality** | A viewer calls all three operations. |
| **Purpose** | Viewers have read-only access. |
| **Result** | **PASS**. Both reports worked, the dispatch was denied, and nothing was sent or written. |
| **Runs / time** | 1 / 0.05 s |

### TC-079 `anOperatorMayDispatchAndReadReports`

| | |
|---|---|
| **Functionality** | An operator dispatches twice and reads both reports. |
| **Purpose** | Operators must have full access. |
| **Result** | **PASS**. 8/6/2, then `NO_WORK`; the reports showed 7 sent and 3 failures. |
| **Runs / time** | 1 / 0.15 s |

### TC-080 `validationAndUnknownAlertErrorsStillReachAnAuthorisedCaller`

| | |
|---|---|
| **Functionality** | An operator uses alerts 0, 999 and 103. |
| **Purpose** | Security must not hide ordinary errors. |
| **Result** | **PASS**. An invalid-input error, a not-found error and an empty list, as expected. |
| **Runs / time** | 1 / 0.07 s |

### TC-081 `anUnrelatedRoleIsDeniedEverything`

| | |
|---|---|
| **Functionality** | A signed-in user with the role `AUDITOR` calls all three operations. |
| **Purpose** | Being signed in is not enough; the role must be allowed. |
| **Result** | **PASS**. All three were denied. |
| **Runs / time** | 1 / 0.04 s |

### TC-082 `theConfiguredAccountsAuthenticateWithTheirRoles`

| | |
|---|---|
| **Functionality** | Signs in as `operator` and as `viewer`. |
| **Purpose** | The two accounts must exist with the right roles. |
| **Result** | **PASS**. Both signed in, each with exactly its own role. |
| **Runs / time** | 1 / 0.69 s |

### TC-083 `aWrongPasswordOrUnknownUserIsRejected`

| | |
|---|---|
| **Functionality** | Signs in with a wrong password and with an unknown user. |
| **Purpose** | Bad sign-ins must fail. |
| **Result** | **PASS**. Both were rejected with the same type of error, so it does not show whether the user exists. |
| **Runs / time** | 1 / 0.15 s |

### TC-084 `passwordsAreStoredHashed`

| | |
|---|---|
| **Functionality** | Reads the stored operator password. |
| **Purpose** | Passwords must never be kept as plain text. |
| **Result** | **PASS**. It is a BCrypt hash that matches only the operator's password. |
| **Runs / time** | 1 / 0.16 s |

## 10. Cache

[`CachingDeliveryDaoTest`](../src/test/java/warning/dao/CachingDeliveryDaoTest.java). The cache that remembers which alerts exist.

### TC-085 `aKnownAlertIsLookedUpOnlyOnce`

| | |
|---|---|
| **Functionality** | Asks three times whether alert 101 exists. |
| **Purpose** | The cache must actually save queries. |
| **Result** | **PASS**. One query for three questions. |
| **Runs / time** | 1 / under 0.01 s |

### TC-086 `anUnknownAlertIsNotCachedSoItIsSeenOnceCreated`

| | |
|---|---|
| **Functionality** | Asks for alert 999 twice, creates it, and asks again. |
| **Purpose** | A new alert must be usable at once. |
| **Result** | **PASS**. "No" was asked again each time, and the alert was found as soon as it existed. |
| **Runs / time** | 1 / under 0.01 s |

### TC-087 `aFullCacheEvictsAndStaysWithinItsLimit`

| | |
|---|---|
| **Functionality** | Puts 50 alerts through a cache limited to 10. |
| **Purpose** | Memory use must be bounded. |
| **Result** | **PASS**. At most 10 entries remained, and alerts 1 and 50 were still answered correctly. |
| **Runs / time** | 1 / under 0.01 s |

### TC-088 `anEntryIsLookedUpAgainAfterItExpires`

| | |
|---|---|
| **Functionality** | Moves a test clock forward 9 minutes, then 2 more. |
| **Purpose** | An alert removed from the database must not be remembered forever. |
| **Result** | **PASS**. Still cached at 9 minutes, and looked up again at 11. |
| **Runs / time** | 1 / under 0.01 s |

### TC-089 `bothCollaboratorsAreRequired`

| | |
|---|---|
| **Functionality** | Creates the cache layer without a data layer, and without a cache. |
| **Purpose** | A wiring mistake should fail at once. |
| **Result** | **PASS**. Both were rejected. |
| **Runs / time** | 1 / under 0.01 s |

### TC-090 `deliveryDataIsAlwaysReadFresh`

| | |
|---|---|
| **Functionality** | Records a result and reads the pending rows and summary again. |
| **Purpose** | Only alert existence may be cached; old delivery data could cause a repeat send. |
| **Result** | **PASS**. The pending count went from 2 to 1 immediately in both. |
| **Runs / time** | 1 / under 0.01 s |

### TC-091 `theServiceWorksUnchangedBehindTheCache`

| | |
|---|---|
| **Functionality** | Runs two dispatches through the cache layer. |
| **Purpose** | Adding the cache must not change behaviour. |
| **Result** | **PASS**. `PROCESSED` 2/1/1, then `NO_WORK`. |
| **Runs / time** | 1 / under 0.01 s |

## 11. Request and response objects

[`DtoValidationTest`](../src/test/java/warning/dto/DtoValidationTest.java). The validation rules and the exact fields.

### TC-092 `alertIdMustBePositiveEverywhere`

| | |
|---|---|
| **Functionality** | Uses three alert IDs that are not positive in both request objects and the shared ID check. |
| **Purpose** | The same rule must apply everywhere. |
| **Result** | **PASS**. All were rejected. |
| **Runs / time** | 3 / under 0.01 s |

### TC-093 `failurePageRejectsLimitOrOffsetOutOfRange`

| | |
|---|---|
| **Functionality** | Creates pages with limits 0, 51 and -1, and with offset -1. |
| **Purpose** | Values just outside the range must fail. |
| **Result** | **PASS**. All four were rejected. |
| **Runs / time** | 4 / 0.01 s |

### TC-094 `failurePageAcceptsTheInclusiveBounds`

| | |
|---|---|
| **Functionality** | Creates pages with limits 1, 50 and 25, the last with offset 1000. |
| **Purpose** | Values on the edge of the range must be allowed. |
| **Result** | **PASS**. All three were accepted with their values unchanged. |
| **Runs / time** | 3 / under 0.01 s |

### TC-095 `dispatchResultCountsMustAddUp`

| | |
|---|---|
| **Functionality** | Creates correct results and three impossible ones. |
| **Purpose** | A result can never contradict itself. |
| **Result** | **PASS**. Correct results were accepted. Counts that do not add up, `BUSY` with attempts, and `PROCESSED` without any were rejected. |
| **Runs / time** | 1 / 0.13 s |

### TC-096 `channelSummaryTotalCoversEveryStatus`

| | |
|---|---|
| **Functionality** | Creates a summary with a wrong total and one without a channel. |
| **Purpose** | Report totals must always be consistent. |
| **Result** | **PASS**. Both were rejected. |
| **Runs / time** | 1 / under 0.01 s |

### TC-097 `aViolationNamesTheFieldTheRuleAndTheValue`

| | |
|---|---|
| **Functionality** | Reads the messages for one wrong value, several wrong values and a wrong total. |
| **Purpose** | The API shows these messages, so they must be clear and stable. |
| **Result** | **PASS**. All matched exactly, for example "limit must be between 1 and 50, got 51". With several errors, the first field was named. |
| **Runs / time** | 1 / under 0.01 s |

### TC-098 `missingOrBlankValuesAreRejected`

| | |
|---|---|
| **Functionality** | Leaves out the name, channel, error code or outcome, and uses delivery ID 0. |
| **Purpose** | Incomplete objects must not exist. |
| **Result** | **PASS**. All five were rejected. |
| **Runs / time** | 1 / under 0.01 s |

### TC-099 `dtosExposeExactlyTheRequiredFields`

| | |
|---|---|
| **Functionality** | Compares the field names of all five objects with the brief. |
| **Purpose** | No field may be missing, renamed or added by accident. |
| **Result** | **PASS**. All five matched, in the same order. |
| **Runs / time** | 1 / under 0.01 s |

### TC-100 `dtosAreImmutableRecords`

| | |
|---|---|
| **Functionality** | Checks that all five objects are Java records. |
| **Purpose** | Objects shared between threads must not have fields that can be reassigned. |
| **Result** | **PASS**. All five are records. |
| **Runs / time** | 1 / under 0.01 s |

## 12. Settings

[`PropertiesTest`](../src/test/java/warning/config/PropertiesTest.java). Wrong settings must be found when the application starts.

### TC-101 `theWorkerLimitMustBeAtLeastOne`

| | |
|---|---|
| **Functionality** | Tries limits 1 and 0, and a negative shutdown timeout. |
| **Purpose** | A limit of 0 would mean that nothing is ever sent. |
| **Result** | **PASS**. Limit 1 with a zero timeout was accepted; limit 0 and the negative timeout were rejected. |
| **Runs / time** | 1 / under 0.01 s |

### TC-102 `theCacheSettingsMustNotBeNegative`

| | |
|---|---|
| **Functionality** | Tries zero and negative cache sizes and lifetimes. |
| **Purpose** | A negative setting has no meaning. |
| **Result** | **PASS**. Zero was accepted; both negative values were rejected. |
| **Runs / time** | 1 / under 0.01 s |
