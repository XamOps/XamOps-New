"""XamAI trace bridge.

xamops-service (Java) cannot use Kytte's Python SDK, so it posts one small JSON event per XamAI answer here and this
service writes the trace with the official SDK. Reachable only on the xamops docker network. Never blocks or fails
XamAI: if Kytte is unconfigured or down, events are dropped and counted, and /health says so.
"""
import asyncio
import logging
import time
from contextlib import asynccontextmanager

from fastapi import FastAPI, Response

import config
import secret
import tracing
from events import Event

logging.basicConfig(level=config.LOG_LEVEL, format='%(asctime)s %(levelname)s %(name)s %(message)s')
log = logging.getLogger('xamai-bridge')

# A bounded queue: if Kytte is slow the oldest-not-yet-sent events wait, and past this many new ones are dropped.
QUEUE_MAX = 500


class Bridge:
    def __init__(self) -> None:
        self.client = None
        self.state = 'not_configured'  # not_configured | connecting | connected | failed
        self.sent = 0
        self.dropped = 0
        self.errors = 0
        self._last_try = 0.0
        self._lock = asyncio.Lock()
        self.queue: asyncio.Queue[Event] = asyncio.Queue(maxsize=QUEUE_MAX)

    async def ensure_client(self) -> bool:
        """Connects to Kytte if not yet connected. Retries at most once per RETRY_SECONDS, so adding the key to the
        secret later needs no redeploy."""
        if self.client is not None:
            return True
        async with self._lock:
            if self.client is not None:
                return True
            if time.monotonic() - self._last_try < config.RETRY_SECONDS and self._last_try:
                return False
            self._last_try = time.monotonic()
            token = secret.load_token()
            if not config.KYTTE_URL or not token:
                self.state = 'not_configured'
                return False
            self.state = 'connecting'
            try:
                from aigie import Aigie  # imported late: the service still starts if the SDK misbehaves
                client = Aigie(kytte_url=config.KYTTE_URL, kytte_token=token, agent_name=config.AGENT_NAME)
                await client.initialize()
                self.client = client
                self.state = 'connected'
                log.info('connected to Kytte at %s', config.KYTTE_URL)
                return True
            except Exception as e:
                self.state = 'failed'
                log.warning('could not connect to Kytte: %s', type(e).__name__)
                return False

    def offer(self, ev: Event) -> bool:
        try:
            self.queue.put_nowait(ev)
            return True
        except asyncio.QueueFull:
            self.dropped += 1
            return False

    async def worker(self) -> None:
        while True:
            ev = await self.queue.get()
            try:
                if not await self.ensure_client():
                    self.dropped += 1
                    continue
                await tracing.record(self.client, ev)
                self.sent += 1
            except Exception as e:
                self.errors += 1
                log.warning('could not write trace: %s', type(e).__name__)
            finally:
                self.queue.task_done()

    async def close(self) -> None:
        if self.client is not None:
            try:
                await asyncio.wait_for(self.client.close(), timeout=5)
            except Exception:  # shutting down anyway
                pass


bridge = Bridge()


@asynccontextmanager
async def lifespan(_: FastAPI):
    task = asyncio.create_task(bridge.worker())
    await bridge.ensure_client()
    yield
    task.cancel()
    await bridge.close()


app = FastAPI(title='XamAI trace bridge', version=config.VERSION, lifespan=lifespan, docs_url=None, redoc_url=None)


def sdk_report(client) -> dict:
    """What the Kytte SDK itself says about its connection. "connected" from this service only means start-up did not
    crash; the SDK finds out in the background whether Kytte accepted the key and can be reached."""
    if client is None:
        return {}
    try:
        report = dict(client.sdk_status())
        report.pop('init_id', None)
        errors = [str(e)[:200] for e in getattr(client, '_init_errors', [])][:5]
        if errors:
            report['init_errors'] = errors
        return report
    except Exception as e:
        return {'status_error': type(e).__name__}


def kytte_state(state: str, sdk: dict) -> str:
    """The bridge's own state, corrected by what the SDK found out afterwards."""
    if state != 'connected':
        return state
    if sdk.get('auth_refused'):
        return 'key_refused'
    if sdk.get('init_status') in ('failed', 'partial') or sdk.get('init_errors'):
        return 'degraded'
    return state


@app.get('/health')
async def health():
    # "healthy" means this service is up; whether Kytte is reachable is reported separately, so a missing key never
    # fails a deploy.
    sdk = sdk_report(bridge.client)
    return {
        'status': 'healthy',
        'version': config.VERSION,
        'kytte': kytte_state(bridge.state, sdk),
        'agent': config.AGENT_NAME,
        'sdk': sdk,
        'sent': bridge.sent,
        'dropped': bridge.dropped,
        'errors': bridge.errors,
        'queued': bridge.queue.qsize(),
    }


@app.post('/v1/events', status_code=202)
async def events(ev: Event, response: Response):
    if not bridge.offer(ev):
        response.status_code = 503
        return {'accepted': False, 'reason': 'queue full'}
    return {'accepted': True}
