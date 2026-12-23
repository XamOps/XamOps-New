/**
 * Plain-language text for stateful data preservation: what each code means for the customer and what to do about
 * it (design 7.2, PD-01 to PD-48). The backend sends the code and a sentence; these are the fix instructions and the
 * labels of the acknowledgements. No raw provider message is ever shown.
 */
export const STATEFUL_FIX: Record<string, string> = {
  STATEFUL_SUSPECTED:
    'Choose one: declare the group stateful and prepare it, or confirm that it is stateless. The conversion waits for your choice.',
  STATEFUL_DECLARED_UNPREPARED: 'Finish the checklist below. The conversion stays blocked until every check passes.',
  STATEFUL_NO_PRESERVABLE_VOLUME:
    'Create a separate data volume for each instance, tag it, mount it and move the application data onto it. Data on the root volume cannot be kept.',
  STATEFUL_NO_SSM:
    'Install the Systems Manager agent and attach an instance profile with Systems Manager access, then wait until the instance shows Online.',
  STATEFUL_VOLUME_MULTIATTACH: 'Use a normal single-attach volume. Multi-attach volumes are not supported.',
  STATEFUL_HEALTH_CONTRACT:
    'Make the health check keep answering while the data volume is being moved, or Auto Scaling may replace the old instance during a move.',
  STATEFUL_SLOT_COUNT: 'Create one data volume per instance, with every instance owning exactly one.',
  STATEFUL_VOLUME_AZ: 'This only informs you: no instance of the group can use a volume in a zone the group does not use.',
  STATEFUL_HOOK_SCRIPT_MISSING:
    'Add the two scripts /opt/xamops/hooks/pre-detach (flush and stop writing) and /opt/xamops/hooks/post-attach (start the application) and make them executable.',
  STATEFUL_AZ_COVERAGE: 'This only informs you: a launch in a zone with no data volume follows the no-volume rule.',
  STATEFUL_INSTANCE_STORE: 'Instance store is erased when an instance stops. Move that data to an EBS data volume.',
  STATEFUL_VOLUME_DOT: 'Turn off "delete on termination" for the data volume.',
  STATEFUL_VOLUME_UNTAGGED: 'Add the tags xamops:slot-group, xamops:slot, xamops:slot-device and xamops:slot-mount to the data volume.',
  STATEFUL_VOLUME_FOREIGN_OWNER: 'A data volume is attached to an instance that is not in this group. Detach it or fix the tag.',
  STATEFUL_HOOK_CONFLICT: 'The group already has a lifecycle hook that conflicts, or it has too many hooks. Remove or rename it.',
  STATEFUL_EVENT_PATH_NOT_ACTIVE: 'XamOps is not receiving Auto Scaling events for this account yet. Ask support to check the event path.',
  STATEFUL_STACK_TOO_OLD: 'Update the XamOps stack in your account to rw-2026.12.1 or later.',
  STATEFUL_STACK_DISABLED: 'Turn on the stack option "AutoSpotting stateful data preservation" and update the stack.',
  STATEFUL_REGION_NOT_READY: 'Update the XamOps stack so the handoff document and the event rule reach this region.',
  STATEFUL_NOT_NITRO: 'Use Nitro instance types. Older types do not expose the volume by its device id.',
  STATEFUL_TOO_MANY_SLOTS: 'Reduce the number of data volumes to the limit shown.',
  ACK_REQUIRED: 'Tick every acknowledgement below before the conversion.',
};
export const ACK_LABEL: Record<string, string> = {
  ACK_ROOT_NOT_PRESERVED: 'I understand that data on the root volume is not kept.',
  ACK_AZ_BOUND: 'I understand that a data volume only moves within its own Availability Zone.',
  ACK_APP_FLUSH: 'My pre-detach script flushes and stops writes, and my post-attach script starts the application.',
  ACK_WRITE_PAUSE: 'I accept a write pause of up to 60 seconds for the shard whose volume moves.',
  ACK_XAMOPS_OUTAGE: 'I understand that if XamOps is unavailable, a held launch is abandoned after its timeout and nothing is deleted.',
  ACK_PERMISSIONS: 'I understand that XamOps never deletes a volume, a snapshot or an instance, and that my role still allows those actions.',
  ACK_APP_NOT_AUTOSTART: 'The application does not start by itself at boot and is not restarted while its volume is away.',
  ACK_SLOTS_INTERCHANGEABLE: 'Any data volume can serve any instance: the data is not tied to one instance.',
  ACK_HEALTH_CONTRACT: 'My health check keeps answering while the data volume is moved.',
  ACK_INSTANCE_STORE_NOT_PRESERVED: 'I understand that instance store data is lost when an instance stops.',
};
/** The guided checklist for creating slot volumes (PD-11): the customer creates the volumes and moves the data. */
export const CHECKLIST: string[] = [
  'Create one EBS data volume per instance, in the zone of that instance. Keep "delete on termination" off.',
  'Tag each volume: xamops:slot-group = the Auto Scaling group name, xamops:slot = a unique name, xamops:slot-device = for example /dev/sdf, xamops:slot-mount = for example /data.',
  'Attach each volume to its instance, create a filesystem, mount it at the mount path and move the application data onto it.',
  'Add /opt/xamops/hooks/pre-detach and /opt/xamops/hooks/post-attach to every instance and make them executable.',
  'Make sure the application is not started at boot or by a supervisor while the volume is away. post-attach starts it.',
  'Check every instance is Online in Systems Manager.',
];
export const SLOT_STATE_LABEL: Record<string, string> = {
  ATTACHED: 'In use',
  FENCED: 'Being moved',
  DETACHING: 'Being moved',
  AVAILABLE: 'Free',
  PENDING_RELEASE: 'Releasing',
  STRANDED: 'Unclaimed',
};
export function statefulFix(code: string): string | null {
  return STATEFUL_FIX[code] ?? null;
}
