"""Strict Session companions (iOS timer companion is optional); Windows remains authoritative host."""

import os

COMPANION_ROLES = ('IOS',)
REQUIRED_ROLES = ('WINDOWS', *COMPANION_ROLES) if os.environ.get('STRICTRECORDS_IOS_REQUIRED') == '1' else ('WINDOWS',)
ALL_PARTICIPANT_ROLES = ('WINDOWS', *COMPANION_ROLES)

