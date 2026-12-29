import asyncio
import sys
from pathlib import Path

import pytest
from fastapi.testclient import TestClient

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import app as app_module  # noqa: E402
import config  # noqa: E402
import secret  # noqa: E402
import tracing  # noqa: E402
from events import Event  # noqa: E402


class FakeSpan:
    def __init__(self, log, name, type, parent):
        self.log, self.name, self.type, self.parent = log, name, type, parent
        self.calls = {}

    async def __aenter__(self):
        self.log.append(self)
        return self

    async def __aexit__(self, *a):
        return False

    def __getattr__(self, attr):
        if attr.startswith('set_'):
            return lambda *args, **kw: self.calls.__setitem__(attr, args or kw)
        raise AttributeError(attr)


class FakeTrace:
    def __init__(self, log):
        self.log = log

    async def __aenter__(self):
        return self

    async def __aexit__(self, *a):
        return False

    def span(self, name, type='tool', parent=None):
        return FakeSpan(self.log, name, type, parent)


class FakeClient:
    def __init__(self):
        self.spans, self.trace_kwargs, self.trace_name = [], None, None

    def trace(self, name, **kw):
        self.trace_name, self.trace_kwargs = name, kw
        return FakeTrace(self.spans)


EVENT = {
    'kind': 'chat', 'clientId': 7, 'accountId': '904f8213', 'question': 'what did we spend?', 'answer': 'INR 0.28',
    'protection': 'Azure AI Prompt Shields', 'runtime': 'Foundry Agent Service (xamai-783e171a1a)',
    'modelCalls': 2, 'inputTokens': 3000, 'outputTokens': 77, 'latencyMs': 11009, 'responseIds': ['resp_1'],
    'steps': [{'tool': 'get_spend_summary', 'arguments': '{"accountId":"904f8213"}', 'result': '{"mtd":0.28}'},
              {'tool': 'search_logs', 'arguments': 'not json', 'withheld': True}],
}


async def test_event_becomes_agent_tool_and_llm_spans():
    client = FakeClient()
    await tracing.record(client, Event(**EVENT))

    assert client.trace_name == 'xamai.chat'
    kw = client.trace_kwargs
    assert kw['user_id'] == 'client-7'
    assert kw['environment'] == config.ENVIRONMENT
    assert kw['tags'] == ['xamai', 'chat', 'ok']
    assert kw['metadata']['runtime'].startswith('Foundry Agent Service')
    assert kw['input'] == {'question': 'what did we spend?'}

    root, tool1, tool2, llm = client.spans
    assert root.type == 'agent' and root.calls['set_latency'] == (11.009,)
    assert tool1.name == 'get_spend_summary' and tool1.parent is root
    assert tool1.calls['set_input'] == ({'arguments': {'accountId': '904f8213'}},)
    assert tool1.calls['set_output'] == ({'result': '{"mtd":0.28}'},)
    assert tool2.calls['set_input'] == ({'arguments': {'raw': 'not json'}},)
    assert 'set_output' not in tool2.calls  # no content was shared for this step
    assert tool2.calls['set_level'][0] == 'WARNING'
    assert llm.type == 'llm' and llm.name == 'Foundry Agent Service'
    assert llm.calls['set_usage'] == {'prompt_tokens': 3000, 'completion_tokens': 77}


async def test_metadata_only_event_carries_no_content():
    ev = {k: v for k, v in EVENT.items() if k not in ('question', 'answer')}
    ev['steps'] = [{'tool': 'get_spend_summary', 'arguments': '{}'}]
    client = FakeClient()
    await tracing.record(client, Event(**ev))
    assert client.trace_kwargs['input'] is None and client.trace_kwargs['output'] is None
    assert 'set_input' not in client.spans[0].calls and 'set_output' not in client.spans[0].calls


async def test_blocked_and_failed_are_flagged():
    client = FakeClient()
    await tracing.record(client, Event(kind='chat', blocked=True))
    assert client.trace_kwargs['tags'] == ['xamai', 'chat', 'blocked']
    assert client.spans[0].calls['set_level'][0] == 'WARNING'
    client = FakeClient()
    await tracing.record(client, Event(kind='sre', reference='incident 16557', failed=True))
    assert client.trace_name == 'xamai.sre'
    assert client.trace_kwargs['input'] == {'reference': 'incident 16557'}
    assert client.spans[0].calls['set_level'][0] == 'ERROR'


async def test_the_client_is_created_with_an_agent_name(monkeypatch):
    made = {}

    class FakeAigie:
        def __init__(self, **kw):
            made.update(kw)

        async def initialize(self):
            made['initialized'] = True

    monkeypatch.setitem(sys.modules, 'aigie', type('M', (), {'Aigie': FakeAigie}))
    monkeypatch.setattr(config, 'KYTTE_URL', 'https://kytte.example/api')
    monkeypatch.setattr(config, 'KYTTE_TOKEN', 'tok')
    monkeypatch.setattr(config, 'AGENT_NAME', 'xamai-uat')
    bridge = app_module.Bridge()

    assert await bridge.ensure_client()
    assert made['agent_name'] == 'xamai-uat' and made['kytte_url'] == 'https://kytte.example/api'
    assert made['initialized'] and bridge.state == 'connected'


def test_health_reports_what_the_sdk_found_out():
    class Sdk:
        _init_errors = ['platform: unreachable [AIGIE-N002]']

        def __init__(self, **status):
            self.status = status

        def sdk_status(self):
            return {'initialized': True, 'init_id': 'x', **self.status}

    refused = app_module.sdk_report(Sdk(init_status='ok', auth_refused=True, buffer_pending=3))
    assert 'init_id' not in refused and refused['buffer_pending'] == 3
    assert app_module.kytte_state('connected', refused) == 'key_refused'
    assert app_module.kytte_state('connected', app_module.sdk_report(Sdk(init_status='partial'))) == 'degraded'

    class Fine(Sdk):
        _init_errors = []

    assert app_module.kytte_state('connected', app_module.sdk_report(Fine(init_status='ok', auth_refused=False))) == 'connected'
    assert app_module.kytte_state('not_configured', {}) == 'not_configured'
    assert app_module.sdk_report(None) == {}


def test_model_label():
    assert tracing.model_label('Azure OpenAI (xamai-chat), Foundry unavailable') == 'Azure OpenAI'
    assert tracing.model_label(None) == 'xamai-model'


def test_event_limits_reject_bad_input():
    with TestClient(app_module.app) as c:
        assert c.post('/v1/events', json={'kind': 'Not Valid!'}).status_code == 422
        assert c.post('/v1/events', json={'steps': [{'tool': 'x'}] * 51}).status_code == 422
        assert c.post('/v1/events', json={'answer': 'x' * 20_001}).status_code == 422


def test_health_is_healthy_even_without_a_key(monkeypatch):
    monkeypatch.setattr(config, 'KYTTE_URL', '')
    monkeypatch.setattr(config, 'KYTTE_TOKEN', '')
    monkeypatch.setattr(config, 'KYTTE_SECRET_ID', '')
    app_module.bridge.client = None
    with TestClient(app_module.app) as c:
        body = c.get('/health').json()
        assert body['status'] == 'healthy' and body['version'] == config.VERSION
        assert body['kytte'] == 'not_configured'
        assert c.post('/v1/events', json=EVENT).status_code == 202


async def test_events_are_written_once_connected(monkeypatch):
    bridge = app_module.Bridge()
    bridge.client = FakeClient()
    bridge.state = 'connected'
    task = asyncio.create_task(bridge.worker())
    assert bridge.offer(Event(**EVENT))
    await asyncio.wait_for(bridge.queue.join(), 2)
    task.cancel()
    assert bridge.sent == 1 and bridge.dropped == 0 and bridge.client.trace_name == 'xamai.chat'


async def test_a_failing_sdk_is_counted_not_raised():
    class Broken(FakeClient):
        def trace(self, *a, **k):
            raise RuntimeError('boom')

    bridge = app_module.Bridge()
    bridge.client = Broken()
    task = asyncio.create_task(bridge.worker())
    bridge.offer(Event(**EVENT))
    await asyncio.wait_for(bridge.queue.join(), 2)
    task.cancel()
    assert bridge.errors == 1 and bridge.sent == 0


async def test_unconfigured_bridge_drops_and_counts(monkeypatch):
    monkeypatch.setattr(config, 'KYTTE_URL', '')
    bridge = app_module.Bridge()
    task = asyncio.create_task(bridge.worker())
    bridge.offer(Event(**EVENT))
    await asyncio.wait_for(bridge.queue.join(), 2)
    task.cancel()
    assert bridge.dropped == 1 and bridge.state == 'not_configured'


def test_a_full_queue_refuses_new_events():
    bridge = app_module.Bridge()
    for _ in range(app_module.QUEUE_MAX):
        assert bridge.offer(Event())
    assert not bridge.offer(Event()) and bridge.dropped == 1


def test_token_comes_from_env_then_secret(monkeypatch):
    monkeypatch.setattr(config, 'KYTTE_TOKEN', '  from-env ')
    assert secret.load_token() == 'from-env'
    monkeypatch.setattr(config, 'KYTTE_TOKEN', '')
    monkeypatch.setattr(config, 'KYTTE_SECRET_ID', '')
    assert secret.load_token() == ''


def test_secret_failure_never_leaks(monkeypatch, caplog):
    monkeypatch.setattr(config, 'KYTTE_TOKEN', '')
    monkeypatch.setattr(config, 'KYTTE_SECRET_ID', 'uat/xamops_app')

    class Boto:
        def client(self, *a, **k):
            raise PermissionError('AccessDenied for arn:secret-value-here')

    monkeypatch.setitem(sys.modules, 'boto3', Boto())
    with caplog.at_level('WARNING'):
        assert secret.load_token() == ''
    assert 'PermissionError' in caplog.text and 'secret-value-here' not in caplog.text


async def test_other_kinds_get_their_own_trace_name():
    client = FakeClient()
    await tracing.record(client, Event(kind='task', modelCalls=1))
    assert client.trace_name == 'xamai.task'
