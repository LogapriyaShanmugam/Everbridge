# Test report

**Result: 219 test runs, 0 failures, 0 errors, 0 skipped.** They come from 110 test cases; the race
tests repeat 5 to 50 times because a race may not show up on a single try.

| | |
|---|---|
| Date | 25 December 2026 |
| Command | `./mvnw test` (Windows: `mvnw.cmd test`) |
| Environment | macOS, Java 17.0.21, Maven 3.10.3, MySQL 8.4.13 |
| Time in tests | about 17 seconds |

## 1. Results by class

| Test class | Test cases | Runs | Failures | Time | Needs MySQL |
|---|---|---|---|---|---|
| `service/DispatchConcurrencyTest` | 13 | 13 | 0 | 1.13 s | no |
| `service/DispatchRaceTest` | 10 | 106 | 0 | 0.38 s | no |
| `service/DispatchLoadTest` | 2 | 2 | 0 | 0.14 s | no |
| `mysql/MySqlConcurrencyTest` | 7 | 20 | 0 | 2.91 s | yes |
| `mysql/MySqlDispatchTest` | 10 | 10 | 0 | 0.55 s | yes |
| `web/DeliveryControllerTest` | 19 | 19 | 0 | 6.93 s | yes |
| `web/DeliveryControllerFaultTest` | 6 | 6 | 0 | 1.56 s | yes |
| `web/ServiceUnavailableTest` | 9 | 9 | 0 | 0.15 s | no |
| `security/SecurityIntegrationTest` | 9 | 9 | 0 | 3.33 s | yes |
| `dao/CachingDeliveryDaoTest` | 7 | 7 | 0 | 0.01 s | no |
| `dto/DtoValidationTest` | 16 | 16 | 0 | 0.21 s | no |
| `config/PropertiesTest` | 2 | 2 | 0 | 0.01 s | no |
| **Total** | **110** | **219** | **0** | | |

## 2. Concurrency requirements in the brief

| Requirement | Tested by | Result |
|---|---|---|
| Calls overlap, up to a limit of 4 and never beyond | `callsOverlapUpToTheLimitAndASecondDispatchIsBusy` [limit 4] | pass |
| Repeat with a worker limit of 2 | same test [limit 2] | pass |
| Hold a call open; a second dispatch returns `BUSY` | same test; `anOverlappingDispatchIsBusyAgainstMySqlAndNothingIsSentTwice`; over HTTP, `anOverlappingDispatchOverHttpIsBusyWith200AndReportsStillAnswer` | pass |
| Count calls per ID: exactly one each | the tests above and every `DispatchRaceTest` click test | pass |
| The limit is shared across all alerts | `theLimitIsSharedAcrossAlerts`, `manyAlertsClickedTwiceAtOnceStaySeparateAndWithinTheLimit` | pass |
| Other alerts can use spare capacity | `anotherAlertUsesSpareCapacityWhileOneIsActive` | pass |
| Wait for tasks **and writes** before releasing the guard, even when a worker fails | `aFailedWriteReachesTheCallerOnlyAfterEveryTaskFinished`, `aClickWhileAResultIsStillBeingWrittenIsBusy` | pass |
| Unexpected failures reach the caller; completed writes are kept | `aFailedWriteReachesTheCallerOnlyAfterEveryTaskFinished`, `anUnexpectedGatewayFailureReachesTheCallerAndLeavesTheRowPending`, `workersThatFailTogetherAreAllReported` | pass |
| Release connections before gateway calls | `noConnectionIsHeldWhileGatewayCallsAreOpen` | pass |
| Interruption policy: the batch completes and the flag is restored | `interruptingTheCallerDoesNotAbandonTheBatch`, `aCallerInterruptedBeforehandStillCompletesTheBatchAndKeepsItsFlag` | pass |
| Workers shut down cleanly | `closeWaitsForTheActiveRunAndThenRejectsNewWork`, `closeInterruptsWorkersThatOutliveTheShutdownTimeout`, `closingDuringARushLosesAndRepeatsNothing`, `workerThreadsAreReusedAndEndWithTheService` | pass |
| Use coordination primitives and bounded waits | latches, semaphores and barriers throughout; no `Thread.sleep` in the concurrency tests | met |

## 3. Concurrency tests in detail

### `DispatchConcurrencyTest` (in memory)

| Test | Situation | What must hold |
|---|---|---|
| `callsOverlapUpToTheLimitAndASecondDispatchIsBusy` (limits 4 and 2) | gateway calls held open, then a second click | overlap equals the limit, the second click is `BUSY`, each ID sent once, a later click is `NO_WORK` |
| `outcomesAreMappedFromTheGatewayAnswer` | the simulator's three answers | `SENT`, `REJECTED` and `IO_ERROR` are stored correctly |
| `aBatchWhereEveryDeliveryFailsIsStillProcessed` | every delivery fails | `PROCESSED`, 0 sent |
| `anotherAlertUsesSpareCapacityWhileOneIsActive` | alert 101 is held, alert 102 is dispatched | 102 finishes while 101 is still running |
| `theLimitIsSharedAcrossAlerts` | two alerts, limit 2 | never more than 2 calls in total |
| `aFailedWriteReachesTheCallerOnlyAfterEveryTaskFinished` | one write fails while other calls are open | still `BUSY`, then the failure is reported with the counts, and completed writes are kept |
| `anUnexpectedGatewayFailureReachesTheCallerAndLeavesTheRowPending` | a bug in the gateway | the caller gets the cause and the row stays `PENDING` |
| `interruptingTheCallerDoesNotAbandonTheBatch` | the caller is interrupted during the run | the batch completes and the interrupt flag is restored |
| `closeWaitsForTheActiveRunAndThenRejectsNewWork` | `close()` during a run | the run finishes, then new work is refused |
| `closeInterruptsWorkersThatOutliveTheShutdownTimeout` | calls outlast the shutdown timeout | the waiting caller is released and unsent rows stay `PENDING` |
| `invalidInputIsRejectedBeforeAnyQuery` | invalid IDs and pages | no query is made |
| `unknownAndEmptyAlertsAreDifferent` | alerts 999 and 103 | an error for the unknown one, `NO_WORK` for the empty one |

### `DispatchRaceTest` (in memory)

| Test | Runs | Situation | What must hold |
|---|---|---|---|
| `ofManySimultaneousClicksExactlyOneRunsAndTheRestAreBusy` | 20 | 32 callers released together, gateway calls held open | 1 `PROCESSED` (8/6/2), 31 `BUSY`, each ID sent once |
| `clicksRacingAFastRunNeverSendADeliveryTwice` | 50 | 16 callers, nothing held, so clicks land before, during and after the run | exactly one `PROCESSED`, each ID sent once |
| `manyAlertsClickedTwiceAtOnceStaySeparateAndWithinTheLimit` | 10 | 10 alerts, 2 clicks each, limit 3 | one run per alert, counts not mixed, never more than 3 calls at once |
| `aClickWhileTheRowsAreStillLoadingIsBusy` | 1 | the first run is stopped inside the pending-rows query | the second click is `BUSY` and loads nothing |
| `aClickWhileAResultIsStillBeingWrittenIsBusy` | 1 | all 8 calls are done, one write is stopped | the run is not finished and the alert is still `BUSY` |
| `aFailedLoadReleasesTheGuard` | 1 | the pending-rows query fails | nothing is sent and the alert can be dispatched again |
| `workersThatFailTogetherAreAllReported` | 1 | 4 workers fail at the same moment | one failure is the cause, the other three are attached to it |
| `aCallerInterruptedBeforehandStillCompletesTheBatchAndKeepsItsFlag` | 1 | the caller is already interrupted when it calls | the batch completes and the flag is still set |
| `closingDuringARushLosesAndRepeatsNothing` | 20 | `close()` while 8 alerts are being dispatched | every delivery is either sent once and recorded, or not sent and still `PENDING` |
| `workerThreadsAreReusedAndEndWithTheService` | 1 | 40 deliveries, limit 4 | exactly 4 threads are used, and none outlives `close()` |

### `MySqlConcurrencyTest` (real database)

| Test | Runs | Situation | What must hold |
|---|---|---|---|
| `noConnectionIsHeldWhileGatewayCallsAreOpen` | 1 | 4 gateway calls held open | the connection pool reports 0 connections in use |
| `simultaneousClicksOnTwoAlertsWriteEveryRowOnce` | 5 | 20 callers on alerts 101 and 102 | 101 gives 8/6/2, 102 gives 6/4/2, 14 calls, every row has an attempt count of 1 |
| `ofSeveralWritersOnOneRowExactlyOneWins` | 10 | 8 writers record different results for delivery 1003 | one succeeds, 7 get an error, and the row holds the winner's result |
| `aWriteWaitingForARowLockKeepsTheAlertBusyButNotTheReports` | 1 | another transaction has locked row 1003 | the run waits, a second click is `BUSY`, `summary` still answers, and the run completes once the lock is released |
| `aLargeBatchIsWrittenOnceWithEveryConnectionReturned` | 1 | 2,000 deliveries, 50 simultaneous clicks | 1,600 sent and 400 failed, every row written once, 0 connections left in use |
| `afterTheProcessIsKilledSavedResultsStandAndOnlyUnsavedDeliveriesAreSentAgain` | 1 | a separate Java process is killed after the gateway accepts delivery 1006 and before its result is saved | 1003 to 1005 keep their results and are not sent again; the next dispatch completes 1006 to 1010. Delivery 1006 is therefore sent twice |
| `withTwoInstancesEachRowIsWrittenOnceAndTheLaterWriterGetsAnError` | 1 | two service instances dispatch alert 101 at the same time | every row is written once and the later instance gets an error. Each instance does send all 8 messages, because the guard belongs to one instance, as the brief specifies |

### `DispatchLoadTest` (in memory)

| Test | Situation | What must hold |
|---|---|---|
| `aLargeBatchClickedByManyCallersIsSentOnce` | 5,000 deliveries, 200 simultaneous clicks | one run (4,000 sent, 1,000 failed), each ID sent once, never more than 4 calls at once |
| `aLongSeriesOfRunsLeavesNoAlertBusyAndNoExtraThreads` | 2,000 alerts dispatched by 20 callers | every run completes on the same 4 threads and no alert is left `BUSY` |

## 4. Do the tests catch real bugs?

Eight bugs were planted one at a time in a copy of the project, and the concurrency tests were run
against each. All eight were caught.

| Planted bug | Result | Caught by (examples) |
|---|---|---|
| None (unchanged code) | all pass | |
| Pending rows loaded before the guard is taken | caught | `aClickWhileTheRowsAreStillLoadingIsBusy` |
| Guard checks, then adds, in two steps | caught | `ofManySimultaneousClicksExactlyOneRunsAndTheRestAreBusy`, `simultaneousClicksOnTwoAlertsWriteEveryRowOnce` |
| Database connection held during the gateway call | caught | `noConnectionIsHeldWhileGatewayCallsAreOpen` |
| No guard at all | caught | `callsOverlapUpToTheLimitAndASecondDispatchIsBusy`, `clicksRacingAFastRunNeverSendADeliveryTwice` |
| Guard not released after an error | caught | `aFailedLoadReleasesTheGuard`, `aFailedWriteReachesTheCallerOnlyAfterEveryTaskFinished` |
| No limit on worker threads | caught | `theLimitIsSharedAcrossAlerts`, `workerThreadsAreReusedAndEndWithTheService` |
| Dispatch does not wait for writes | caught | `aClickWhileAResultIsStillBeingWrittenIsBusy` |
| `UPDATE` does not check `status = 'PENDING'` | caught | `ofSeveralWritersOnOneRowExactlyOneWins` |

The two-step guard is a matter of timing, so not every repeat exposes it: 2 of 20 repeats of the
32-click test and 4 of 5 repeats of the two-alert test failed. That is why these tests repeat.

## 5. Running the tests

```
./mvnw test                                                   # everything
./mvnw test -Dtest='Dispatch*Test,MySqlConcurrencyTest'       # concurrency only
```

In PowerShell use `.\mvnw.cmd` and put the `-Dtest=...` argument in double quotes. The MySQL tests
drop and recreate the `alerts`, `recipients` and `deliveries` tables in the configured database, so
do not run two test runs against the same database at once. Per-test results are written to
`target/surefire-reports`.
