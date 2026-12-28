"""Turns one XamAI event into a Kytte trace: an agent span, a child span per tool call and one for the model."""
import json
from typing import Any

import config
from events import Event



def _parsed(arguments: str) -> Any:
    try:
        return json.loads(arguments)
    except ValueError:
        return {'raw': arguments}


def model_label(runtime: str | None) -> str:
    """'Foundry Agent Service (xamai-1a2b), Foundry unavailable' -> 'Foundry Agent Service'."""
    if not runtime:
        return 'xamai-model'
    return runtime.split(',')[0].split('(')[0].strip() or 'xamai-model'


async def record(client: Any, ev: Event) -> None:
    """Writes the trace. Raises on SDK errors; the caller counts them and carries on."""
    name = f'xamai.{ev.kind}'
    status = 'blocked' if ev.blocked else 'failed' if ev.failed else 'incomplete' if ev.stoppedEarly else 'ok'
    metadata = {
        'xamai_kind': ev.kind,
        'status': status,
        'reference': ev.reference,
        'account_id': ev.accountId,
        'client_id': ev.clientId,
        'runtime': ev.runtime,
        'protection': ev.protection,
        'model_calls': ev.modelCalls,
        'tool_calls': len(ev.steps),
        'response_ids': ev.responseIds,
    }
    metadata = {k: v for k, v in metadata.items() if v not in (None, [], '')}
    tags = ['xamai', ev.kind, status]
    async with client.trace(
        name,
        metadata=metadata,
        tags=tags,
        user_id=f'client-{ev.clientId}' if ev.clientId is not None else None,
        environment=config.ENVIRONMENT,
        input={'question': ev.question} if ev.question else ({'reference': ev.reference} if ev.reference else None),
        output={'answer': ev.answer} if ev.answer else None,
    ) as trace:
        async with trace.span(name, type='agent') as root:
            root.set_latency(ev.latencyMs / 1000.0)
            root.set_agent_type(name)
            root.set_metadata(metadata)
            if ev.question:
                root.set_input({'question': ev.question})
            if ev.answer:
                root.set_output({'answer': ev.answer})
            if ev.blocked:
                root.set_level('WARNING', 'blocked by the safety screen')
            elif ev.failed or ev.stoppedEarly:
                root.set_level('ERROR', 'no answer' if ev.failed else 'stopped at the step limit')

            for step in ev.steps:
                async with trace.span(step.tool, type='tool', parent=root) as span:
                    span.set_input({'arguments': _parsed(step.arguments)})
                    if step.result is not None:
                        span.set_output({'result': step.result})
                    if step.withheld:
                        span.set_level('WARNING', 'result withheld by the safety screen')

            if ev.modelCalls:
                async with trace.span(model_label(ev.runtime), type='llm', parent=root) as llm:
                    llm.set_model(model_label(ev.runtime))
                    llm.set_usage(prompt_tokens=ev.inputTokens, completion_tokens=ev.outputTokens)
                    llm.set_metadata({'model_calls': ev.modelCalls, 'runtime': ev.runtime})
