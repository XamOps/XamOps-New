"""Finds the Kytte ingest key without it ever being written to disk or logged."""
import json
import logging

import config

log = logging.getLogger('xamai-bridge')


def load_token() -> str:
    """The ingest key, or '' when none is configured yet."""
    if config.KYTTE_TOKEN:
        return config.KYTTE_TOKEN.strip()
    if not config.KYTTE_SECRET_ID:
        return ''
    try:
        import boto3  # imported here so local runs and tests need no AWS libraries
        client = boto3.client('secretsmanager', region_name=config.AWS_REGION)
        raw = client.get_secret_value(SecretId=config.KYTTE_SECRET_ID).get('SecretString') or '{}'
        return str(json.loads(raw).get(config.KYTTE_SECRET_KEY, '')).strip()
    except Exception as e:  # missing permission, no such secret, network: report the type, never the value
        log.warning('could not read %s from secret %s: %s', config.KYTTE_SECRET_KEY, config.KYTTE_SECRET_ID,
                    type(e).__name__)
        return ''
