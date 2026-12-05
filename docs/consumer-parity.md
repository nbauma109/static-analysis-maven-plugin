# Consumer parity validation

The plugin owns comparisons with downstream SonarCloud projects. The historical
Transformer API regression remains a separate reproducible test. The live
consumer workflow retrieves a complete master inventory using the pinned
SonarCloud reporter's inventory implementation, checks out exactly the analyzed
revision, builds the candidate plugin and compares production and test findings.
Incomplete inventories, failed builds and missing revision metadata fail the job.
Differences are reported, not silently counted as equivalent or automatically
treated as regressions. Same-line matches require review; repeated occurrences
are preserved.

The initial matrix covers jd-util, jd-core, jd-core-v0, Transformer API, NetBeans
Visual Diff Standalone and Procyon. GUI and Eclipse Tycho builds require separate
platform-aware preparation before they can be added. Reports and raw logs are
retained as workflow artifacts. SonarCloud remains authoritative for server-only
security, newer rule implementations and unsupported symbolic analysis.

Consumer projects should retain their normal local static analysis and SonarCloud
reporter workflows. Remove duplicated parity jobs only after the centralized
replacement has passed against the corresponding project. Review cloud-only and
local-only findings individually, recording rule, revision, source range, profile
and classpath before modifying a detector.
