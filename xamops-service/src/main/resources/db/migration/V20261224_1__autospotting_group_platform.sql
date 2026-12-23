-- The platform of a group's instances (from the sweep's DescribeInstances read), so a group with no live
-- instance (deleted, reverted, scaled to zero) can still be priced. Runtime column like last_capacity.
ALTER TABLE spot_group ADD COLUMN IF NOT EXISTS platform_details VARCHAR(64);
