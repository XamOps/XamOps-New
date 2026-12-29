"""Settings for the XamAI trace bridge. Everything comes from the environment; nothing secret has a default."""
import os

# The CI deploy gate reads this line (sed on "VERSION = '...'"), so keep its exact shape.
VERSION = '1.0.1'

PORT = int(os.getenv('PORT', '5003'))
LOG_LEVEL = os.getenv('LOG_LEVEL', 'INFO')

# Kytte platform URL, e.g. https://xammer-prod.kytte.ai/api. Not a secret.
KYTTE_URL = os.getenv('KYTTE_URL', '')
# The ingest key, in order of preference: KYTTE_TOKEN (local runs), else this key of an AWS Secrets Manager secret
# (the same secret xamops-service reads on UAT, read through the host's instance role).
KYTTE_TOKEN = os.getenv('KYTTE_TOKEN', '')
KYTTE_SECRET_ID = os.getenv('KYTTE_SECRET_ID', '')
KYTTE_SECRET_KEY = os.getenv('KYTTE_SECRET_KEY', 'KYTTE_INGEST_KEY')
AWS_REGION = os.getenv('AWS_REGION', 'ap-south-1')

# The agent Kytte lists under Agents. Kytte registers an agent (identity and heartbeat) only when the client is
# created with a name, so without this traces arrive but no agent shows up.
AGENT_NAME = os.getenv('KYTTE_AGENT_NAME', 'xamai')

# Shown in Kytte on every trace so UAT and prod traffic never mix.
ENVIRONMENT = os.getenv('KYTTE_ENVIRONMENT', 'uat')
# Seconds between attempts to connect when the key is missing or Kytte was unreachable.
RETRY_SECONDS = int(os.getenv('KYTTE_RETRY_SECONDS', '60'))
