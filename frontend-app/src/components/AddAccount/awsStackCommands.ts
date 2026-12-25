/**
 * The AWS CLI and Terraform equivalents of the CloudFormation console link XamOps generates, for
 * teams that do not click through the console.
 *
 * Built from the link itself rather than from a second copy of its parameters, so the three setup
 * methods can never disagree: whatever the backend puts in the link (template, stack name, External
 * ID, callback, inventory queue, CUR bucket) is what the command passes.
 */

export interface StackLaunch {
  region: string;
  templateUrl: string;
  stackName: string;
  parameters: { key: string; value: string }[];
}

/** Splits a query string without URLSearchParams, which would turn a literal "+" into a space. */
function parseQuery(query: string): [string, string][] {
  return query
    .split('&')
    .filter(Boolean)
    .map((pair) => {
      const at = pair.indexOf('=');
      const rawKey = at === -1 ? pair : pair.slice(0, at);
      const rawValue = at === -1 ? '' : pair.slice(at + 1);
      const decode = (s: string) => {
        try {
          return decodeURIComponent(s);
        } catch {
          return s;
        }
      };
      return [decode(rawKey), decode(rawValue)];
    });
}

/**
 * Reads https://console.aws.amazon.com/cloudformation/home?region=R#/stacks/create/review?templateURL=…
 * Returns null for any other shape, and the page then offers the console link only.
 */
export function parseStackLink(link: string): StackLaunch | null {
  let url: URL;
  try {
    url = new URL(link);
  } catch {
    return null;
  }
  const region = url.searchParams.get('region') ?? '';
  const q = url.hash.indexOf('?');
  if (!region || q === -1) return null;
  const entries = parseQuery(url.hash.slice(q + 1));
  const get = (name: string) => entries.find(([k]) => k === name)?.[1] ?? '';
  const templateUrl = get('templateURL');
  const stackName = get('stackName');
  if (!templateUrl || !stackName) return null;
  const parameters = entries
    .filter(([k]) => k.startsWith('param_') && k.length > 'param_'.length)
    .map(([k, value]) => ({ key: k.slice('param_'.length), value }));
  return { region, templateUrl, stackName, parameters };
}

/** Quotes a shell word only when it needs it. */
export function shellQuote(word: string): string {
  return /^[\w@%+=:,./-]+$/.test(word) ? word : `'${word.replace(/'/g, `'\\''`)}'`;
}

/** The connection stack creates named IAM roles, in nested stacks too. */
const CAPABILITIES = ['CAPABILITY_NAMED_IAM'];

export function awsCliCommand(launch: StackLaunch): string {
  const lines = [
    'aws cloudformation create-stack',
    `--region ${shellQuote(launch.region)}`,
    `--stack-name ${shellQuote(launch.stackName)}`,
    `--template-url ${shellQuote(launch.templateUrl)}`,
    `--capabilities ${CAPABILITIES.join(' ')}`,
  ];
  if (launch.parameters.length) {
    // The shorthand syntax splits on commas, so any value holding one needs the JSON form.
    if (launch.parameters.some((p) => p.value.includes(','))) {
      const json = JSON.stringify(launch.parameters.map((p) => ({ ParameterKey: p.key, ParameterValue: p.value })));
      lines.push(`--parameters ${shellQuote(json)}`);
    } else {
      lines.push('--parameters');
      launch.parameters.forEach((p) => lines.push(`  ${shellQuote(`ParameterKey=${p.key},ParameterValue=${p.value}`)}`));
    }
  }
  return lines.map((line, i) => (i < lines.length - 1 ? `${i ? '  ' : ''}${line} \\` : `  ${line}`)).join('\n');
}

function hclString(value: string): string {
  // Function replacements, so "$" in the replacement text is literal.
  const escaped = value
    .replace(/\\/g, () => '\\\\')
    .replace(/"/g, () => '\\"')
    .replace(/\$\{/g, () => '$${')
    .replace(/%\{/g, () => '%%{');
  return `"${escaped}"`;
}

/** An aws_cloudformation_stack resource: the same stack, created by Terraform. */
export function terraformSnippet(launch: StackLaunch): string {
  const width = Math.max(0, ...launch.parameters.map((p) => p.key.length));
  const params = launch.parameters.map((p) => `    ${p.key.padEnd(width)} = ${hclString(p.value)}`).join('\n');
  return [
    '# The stack is created in the same region as the console link.',
    'provider "aws" {',
    '  alias  = "xamops"',
    `  region = ${hclString(launch.region)}`,
    '}',
    '',
    'resource "aws_cloudformation_stack" "xamops_connection" {',
    '  provider     = aws.xamops',
    `  name         = ${hclString(launch.stackName)}`,
    `  template_url = ${hclString(launch.templateUrl)}`,
    `  capabilities = [${CAPABILITIES.map((c) => `"${c}"`).join(', ')}]`,
    ...(launch.parameters.length ? ['', '  parameters = {', params, '  }'] : []),
    '}',
  ].join('\n');
}
