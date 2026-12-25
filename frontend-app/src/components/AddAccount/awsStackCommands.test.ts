import { describe, expect, it } from 'vitest';
import { awsCliCommand, parseStackLink, shellQuote, terraformSnippet } from './awsStackCommands';

// The shape AwsAccountService.generateCloudFormationUrl returns.
const LINK =
  'https://console.aws.amazon.com/cloudformation/home?region=ap-south-1#/stacks/create/review'
  + '?templateURL=https://xamops-templates.s3.amazonaws.com/xamops-readonly-role.yml'
  + '&stackName=XamOps-Connection-Prod&param_XamOpsAccountId=111122223333'
  + '&param_ExternalId=6f1c2d3e-aaaa-bbbb-cccc-1234567890ab'
  + '&param_XamOpsCallbackUrl=https://uat.xamops.com/api/xamops/account-manager/eventbridge-callback'
  + '&param_XamOpsInventoryQueueUrl=' + encodeURIComponent('https://sqs.ap-south-1.amazonaws.com/111122223333/inventory');

describe('parseStackLink', () => {
  it('reads the region, template, stack name and every parameter from the console link', () => {
    const launch = parseStackLink(LINK);
    expect(launch).toEqual({
      region: 'ap-south-1',
      templateUrl: 'https://xamops-templates.s3.amazonaws.com/xamops-readonly-role.yml',
      stackName: 'XamOps-Connection-Prod',
      parameters: [
        { key: 'XamOpsAccountId', value: '111122223333' },
        { key: 'ExternalId', value: '6f1c2d3e-aaaa-bbbb-cccc-1234567890ab' },
        { key: 'XamOpsCallbackUrl', value: 'https://uat.xamops.com/api/xamops/account-manager/eventbridge-callback' },
        { key: 'XamOpsInventoryQueueUrl', value: 'https://sqs.ap-south-1.amazonaws.com/111122223333/inventory' },
      ],
    });
  });

  it('keeps a literal plus sign, which URLSearchParams would turn into a space', () => {
    const launch = parseStackLink(`${LINK}&param_Token=a+b`);
    expect(launch?.parameters[launch.parameters.length - 1]).toEqual({ key: 'Token', value: 'a+b' });
  });

  it('returns null for a link of any other shape', () => {
    expect(parseStackLink('not a url')).toBeNull();
    expect(parseStackLink('https://console.aws.amazon.com/cloudformation/home?region=ap-south-1#/stacks')).toBeNull();
    expect(parseStackLink('https://console.aws.amazon.com/cloudformation/home#/stacks/create/review?templateURL=x&stackName=y')).toBeNull();
  });
});

describe('awsCliCommand', () => {
  it('creates the same stack with the same parameters', () => {
    const cli = awsCliCommand(parseStackLink(LINK)!);
    expect(cli).toContain('aws cloudformation create-stack \\');
    expect(cli).toContain('--region ap-south-1 \\');
    expect(cli).toContain('--stack-name XamOps-Connection-Prod \\');
    expect(cli).toContain('--template-url https://xamops-templates.s3.amazonaws.com/xamops-readonly-role.yml \\');
    expect(cli).toContain('--capabilities CAPABILITY_NAMED_IAM');
    expect(cli).toContain('ParameterKey=ExternalId,ParameterValue=6f1c2d3e-aaaa-bbbb-cccc-1234567890ab');
    expect(cli.trimEnd().endsWith('\\')).toBe(false);
  });

  it('switches to the JSON form when a value holds a comma', () => {
    const cli = awsCliCommand({ region: 'ap-south-1', templateUrl: 't', stackName: 's', parameters: [{ key: 'Names', value: 'a,b' }] });
    expect(cli).toContain(`--parameters '[{"ParameterKey":"Names","ParameterValue":"a,b"}]'`);
  });

  it('quotes shell words only when needed', () => {
    expect(shellQuote('XamOps-Connection-Prod')).toBe('XamOps-Connection-Prod');
    expect(shellQuote("it's here")).toBe(`'it'\\''s here'`);
  });
});

describe('terraformSnippet', () => {
  it('declares an aws_cloudformation_stack in the link’s region', () => {
    const tf = terraformSnippet(parseStackLink(LINK)!);
    expect(tf).toContain('region = "ap-south-1"');
    expect(tf).toContain('resource "aws_cloudformation_stack" "xamops_connection" {');
    expect(tf).toContain('capabilities = ["CAPABILITY_NAMED_IAM"]');
    expect(tf).toMatch(/ExternalId\s+= "6f1c2d3e-aaaa-bbbb-cccc-1234567890ab"/);
  });

  it('escapes Terraform interpolation in values', () => {
    const tf = terraformSnippet({ region: 'r', templateUrl: 't', stackName: 's', parameters: [{ key: 'K', value: '${x} "y"' }] });
    expect(tf).toContain('K = "$${x} \\"y\\""');
  });
});
