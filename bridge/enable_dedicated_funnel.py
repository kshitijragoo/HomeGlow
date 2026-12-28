"""Publish the authenticated dedicated node only after a real phone is approved."""
import json
from pathlib import Path
from tailscale_node import activate_funnel

ROOT=Path(__file__).resolve().parents[1]
if __name__=='__main__':
    config=json.loads((ROOT/'.runtime/server.json').read_text())
    print('Dedicated Home Glow endpoint:',activate_funnel(config))
