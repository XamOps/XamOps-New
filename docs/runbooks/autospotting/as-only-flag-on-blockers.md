# AutoSpotting-only connection: flag-on blockers

The flag `autospotting.only.enabled` stays **false in every environment** (code default false; `application-local`, `application-preprod` and `application-prod` set false). The blockers below gate turning it on. The code is dark behind the flag.

This table replaces the FLAG-ON BLOCKERS table in `.agents/tasks/autospotting-enterprise-2026-10-05/impl/prod-readiness.md` (section near line 577). That file is not tracked in git, so the update lives here.

| # | Blocker | Status | Where |
|---|---|---|---|
| 1 | Fee gate: no fee for time the connection is not controlled | Built, unit and IT tested. Needs product confirmation of the three "not controlled" states (OPEN-4) | `AsControlGapRecorder`, `feature_connection_control_gap` migration, `StateWindows`, `CONNECTION_NOT_CONTROLLED` |
| 2 | OQ-49 UNMANAGED after ROLE_MISSING disconnect or account deletion | Built, unit tested | `AsRoleMissingExit.releaseGroups`, `AwsAccountService.deleteAccount` |
| 3 | OQ-32 notifications (connected, role unusable, disconnected) | Built, unit tested | `NotificationEvent`, `AutoSpottingEmailBuilder`, `AsRoleMissingExit` |
| 4 | Rotate ExternalId UI (PD-AO-06) | Built, frontend tested. Copy needs sign-off (OPEN-1); rotation write window needs a decision (OPEN-2) | `RotateAsDialog`, `AsConnectionStatus` |
| 5 | Update-guide authorization (PD-AO-03 / OQ-05) | Built, unit tested. Admin and impersonated access is unchanged (OPEN-3) | `AutoSpottingAuthorization.UPDATE_GUIDE`, `AsConnectionService.updateGuide` |
| 6 | Template upload/publish to S3 | Mechanism built (script and manual workflow). **Nothing uploaded yet**; UAT first, then prod | `scripts/publish-autospotting-only-template.sh`, `publish-autospotting-only-template.yml` |

## Still open (flag stays OFF)

- **D-3**: never-touch refusal is not visible for a group with desired 0. Needs a live C5 retest.
- **D-6**: the replacement Spot LAUNCH row has no lifecycle or instance type, so `spotLaunches` undercounts. Cause not confirmed. Reproduce in the live retest.
- OPEN-1: placement and wording of the Rotate action.
- OPEN-2: writes use `external_id` only while a rotation is pending; is that window acceptable?
- OPEN-3: who else may fetch the update guide (platform admins, impersonation).
- OPEN-4: confirm the fee-gate "not controlled" states (ROLE_MISSING, STACK_UNREADABLE, CONNECTED with permissions_verified=false).
