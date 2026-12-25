/** Plain-English text of the stored launch-failure reason codes (mirrors LaunchFailureReasons on the server). */
export const FAILURE_REASON_TEXT: Record<string, string> = {
  SPOT_NO_CAPACITY: 'AWS had no Spot capacity',
  SPOT_PRICE_TOO_LOW: 'Max Spot price too low',
  INSUFFICIENT_INSTANCE_CAPACITY: 'AWS had no capacity of this type in the zone',
  CAPACITY_RESERVATION_EMPTY: 'Capacity reservation empty',
  SPOT_INSTANCE_LIMIT_EXCEEDED: 'Spot instance limit reached',
  VCPU_LIMIT_EXCEEDED: 'Spot vCPU limit reached',
  INSTANCE_LIMIT_EXCEEDED: 'Instance limit reached',
  REQUESTED_CONFIGURATION_NOT_SUPPORTED: 'Configuration not supported',
  SECURITY_GROUP_NOT_FOUND: 'Security group missing',
  KEY_PAIR_NOT_FOUND: 'Key pair missing',
  INSTANCE_TYPE_NOT_IN_ZONE: 'Instance type not offered in the zone',
  INVALID_DEVICE_NAME: 'Invalid block device name',
  PLACEMENT_GROUP_NOT_ALLOWED: 'Placement group not allowed for the type',
  EBS_OR_KMS_ACCESS: 'EBS or KMS access problem',
  INSTANCE_UNHEALTHY: 'Instance unhealthy before it entered service',
  UNKNOWN_REASON: 'Reason not recognised',
  // Rows recorded before reasons were stored carry only the coarse class.
  SPOT_CAPACITY: 'AWS had no Spot capacity',
  SPOT_QUOTA: 'Spot quota reached',
  ON_DEMAND: 'On-Demand capacity',
  OTHER: 'Reason not recorded',
};

export const failureReasonText = (code: string): string => FAILURE_REASON_TEXT[code] ?? code;
