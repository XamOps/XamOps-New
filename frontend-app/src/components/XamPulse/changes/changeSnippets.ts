/**
 * Copy-paste steps that send a deploy to XamOps from common CI/CD tools. Each reads the change token from the tool's
 * own secret store (never inlined) and fills title, service, environment, version, commit and run link from the
 * tool's built-in variables.
 */
export type SnippetKind = 'github' | 'gitlab' | 'jenkins' | 'argocd';

export const SNIPPET_KINDS: [SnippetKind, string][] = [['github', 'GitHub Actions'], ['gitlab', 'GitLab CI'], ['jenkins', 'Jenkins'], ['argocd', 'ArgoCD']];

export const ingestUrl = (origin: string): string => `${origin.replace(/\/+$/, '')}/api/v1/agent/xampulse/changes`;

const github = (url: string): string => [
  '# .github/workflows/deploy.yml: add as the last step of the deploy job.',
  '# Save the token as a repository secret named XAMOPS_CHANGE_TOKEN.',
  '- name: Tell XamOps about this deploy',
  '  if: always()',
  '  env:',
  '    XAMOPS_CHANGE_TOKEN: ${{ secrets.XAMOPS_CHANGE_TOKEN }}',
  "    DEPLOY_STATUS: ${{ job.status == 'success' && 'SUCCEEDED' || 'FAILED' }}",
  '  run: |',
  `    curl -sS -X POST "${url}" \\`,
  '      -H "Authorization: Bearer $XAMOPS_CHANGE_TOKEN" \\',
  '      -H "Content-Type: application/json" \\',
  '      --data-binary @- <<EOF',
  '    {"title":"Deploy ${GITHUB_REPOSITORY#*/} ${GITHUB_SHA::7}","service":"${GITHUB_REPOSITORY#*/}","environment":"production","version":"${GITHUB_SHA::7}","commitSha":"$GITHUB_SHA","repo":"$GITHUB_REPOSITORY","status":"$DEPLOY_STATUS","url":"$GITHUB_SERVER_URL/$GITHUB_REPOSITORY/actions/runs/$GITHUB_RUN_ID"}',
  '    EOF',
].join('\n');

const gitlab = (url: string): string => [
  '# .gitlab-ci.yml: runs after the deploy stage.',
  '# Save the token as a masked CI/CD variable named XAMOPS_CHANGE_TOKEN (Settings > CI/CD > Variables).',
  'notify-xamops:',
  '  stage: .post',
  '  image: curlimages/curl:latest',
  '  script:',
  '    - |',
  `      curl -sS -X POST "${url}" \\`,
  '        -H "Authorization: Bearer $XAMOPS_CHANGE_TOKEN" \\',
  '        -H "Content-Type: application/json" \\',
  '        --data-binary @- <<EOF',
  '      {"title":"Deploy $CI_PROJECT_NAME $CI_COMMIT_SHORT_SHA","service":"$CI_PROJECT_NAME","environment":"${CI_ENVIRONMENT_NAME:-production}","version":"$CI_COMMIT_SHORT_SHA","commitSha":"$CI_COMMIT_SHA","repo":"$CI_PROJECT_PATH","url":"$CI_PIPELINE_URL"}',
  '      EOF',
].join('\n');

const jenkins = (url: string): string => [
  '// Jenkinsfile: inside the pipeline block.',
  '// Save the token as a "Secret text" credential with the ID xamops-change-token.',
  'post {',
  '  success {',
  "    withCredentials([string(credentialsId: 'xamops-change-token', variable: 'XAMOPS_CHANGE_TOKEN')]) {",
  "      sh '''",
  `        curl -sS -X POST "${url}" \\`,
  '          -H "Authorization: Bearer $XAMOPS_CHANGE_TOKEN" \\',
  '          -H "Content-Type: application/json" \\',
  '          --data-binary @- <<EOF',
  '{"title":"Deploy $JOB_NAME #$BUILD_NUMBER","service":"$JOB_NAME","environment":"production","version":"$BUILD_NUMBER","commitSha":"$GIT_COMMIT","url":"$BUILD_URL"}',
  'EOF',
  "      '''",
  '    }',
  '  }',
  '}',
].join('\n');

const argocd = (url: string): string => [
  '# argocd-notifications-cm: sends Authorization: Bearer <token> after each successful sync.',
  '# Save the token in argocd-notifications-secret under the key xamops-change-token.',
  '# Then subscribe an Application: notifications.argoproj.io/subscribe.on-deployed.xamops: ""',
  '# For a Helm chart source the revision is a chart version: drop "commitSha" from the body.',
  'data:',
  '  service.webhook.xamops: |',
  `    url: ${url}`,
  '    headers:',
  '    - name: Authorization',
  '      value: Bearer $xamops-change-token',
  '    - name: Content-Type',
  '      value: application/json',
  '  template.xamops-deploy: |',
  '    webhook:',
  '      xamops:',
  '        method: POST',
  '        body: |',
  '          {"title":"Deploy {{.app.metadata.name}} {{.app.status.sync.revision}}","service":"{{.app.metadata.name}}","environment":"{{.app.spec.destination.namespace}}","version":"{{.app.status.sync.revision}}","commitSha":"{{.app.status.sync.revision}}","url":"{{.context.argocdUrl}}/applications/{{.app.metadata.name}}"}',
  '  trigger.on-deployed: |',
  "    - when: app.status.operationState.phase in ['Succeeded'] and app.status.health.status == 'Healthy'",
  '      oncePer: app.status.sync.revision',
  '      send: [xamops-deploy]',
].join('\n');

export function snippet(kind: SnippetKind, url: string): string {
  switch (kind) {
    case 'github': return github(url);
    case 'gitlab': return gitlab(url);
    case 'jenkins': return jenkins(url);
    case 'argocd': return argocd(url);
  }
}

/** A one-line test from a terminal; the token stays in an environment variable. */
export const curlExample = (url: string): string =>
  `curl -sS -X POST "${url}" -H "Authorization: Bearer $XAMOPS_CHANGE_TOKEN" -H "Content-Type: application/json" -d '{"title":"Deploy checkout-api v1.42 to prod","service":"checkout-api","environment":"prod","version":"v1.42","commitSha":"3f9c2ab"}'`;
