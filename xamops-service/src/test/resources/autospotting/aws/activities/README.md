# Launch-failure fixtures: UNVERIFIED against real AWS text

These status messages are written from the AWS Auto Scaling troubleshooting documentation, not copied from UAT
scaling activities. The matchers in `LaunchFailureReasons` / `AwsLaunchFailureClassifier` are therefore unverified
against real wording. A real message that does not match lands in `UNKNOWN_REASON`, which is counted on its own, so a
miss is visible. Replace each file with a real `DescribeScalingActivities` sample (read-only) when one is available.

`SPOT_PRICE_TOO_LOW` is bucketed as `SETUP` (the customer sets the max price), not `AWS_CAPACITY`.
