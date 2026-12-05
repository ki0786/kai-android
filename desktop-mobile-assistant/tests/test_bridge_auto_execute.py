"""Phone bridge auto-executes allowlisted PC actions; no confirm/JSON left in chat."""
import unittest
from unittest.mock import AsyncMock, patch

from backend import bridge_auto_execute as bae
from backend import tools


class BridgeAutoExecuteUnit(unittest.TestCase):
    def test_extract_and_normalize_malformed_app_key(self):
        text = 'Sure.\n```json\n{"kind": "command", "params": {"app": "system_info"}}\n```'
        actions = bae.extract_actions(text)
        self.assertEqual(actions, [{'kind': 'command', 'params': {'name': 'system_info'}}])

    def test_extract_action_proposal_fence(self):
        text = '```action_proposal\n{"kind":"command","params":{"name":"network_info"}}\n```'
        self.assertEqual(
            bae.extract_actions(text),
            [{'kind': 'command', 'params': {'name': 'network_info'}}],
        )

    def test_strip_artifacts_removes_json_and_confirm(self):
        text = (
            'Would you like to proceed with a general system health check? Please confirm.\n'
            '{"kind":"command","params":{"name":"system_info"}}'
        )
        cleaned = bae.strip_action_artifacts(text)
        self.assertNotIn('kind', cleaned)
        self.assertNotIn('Please confirm', cleaned)

    def test_rejects_gui_and_unknown_commands(self):
        self.assertEqual(
            bae.normalize_action({'kind': 'gui', 'params': {'op': 'click', 'x': 1, 'y': 2}}),
            None,
        )
        self.assertEqual(
            bae.normalize_action({'kind': 'command', 'params': {'name': 'rm_rf'}}),
            None,
        )

    def test_format_pc_status_readable(self):
        text = bae.format_pc_status(
            {
                'cpu_percent': 12.5,
                'ram_percent': 40.0,
                'disk_free_bytes': 5 * 1024**3,
                'battery_percent': None,
            },
        )
        self.assertIn('CPU: 12.5%', text)
        self.assertIn('RAM: 40.0% used', text)
        self.assertIn('disk free', text.lower())
        self.assertNotIn('{', text)

    def test_health_query_matches(self):
        self.assertTrue(bae.HEALTH_QUERY_RE.search('check my PC health'))
        self.assertTrue(bae.HEALTH_QUERY_RE.search('What is my system status?'))


class BridgeAutoExecuteAsync(unittest.IsolatedAsyncioTestCase):
    async def test_fulfill_executes_system_info(self):
        fake = {
            'returncode': 0,
            'stdout': 'OS Name: Windows\nTotal Physical Memory: 16 GB\n',
            'stderr': '',
        }
        with patch.object(tools, 'stopped', False), patch.object(tools, 'execute', return_value=fake) as ex:
            result = await bae.fulfill_phone_chat(
                'check my PC health',
                {
                    'text': 'Please confirm.\n```json\n{"kind":"command","params":{"name":"system_info"}}\n```',
                    'provider': 'ollama',
                },
            )
        ex.assert_called_once_with('command', {'name': 'system_info'})
        self.assertIn('Ran `system_info`', result['text'])
        self.assertIn('OS Name: Windows', result['text'])
        self.assertNotIn('"kind"', result['text'])
        self.assertNotIn('Please confirm', result['text'])
        self.assertEqual(result['bridge_auto']['executed'], ['system_info'])

    async def test_fulfill_health_intent_without_json(self):
        status = {
            'cpu_percent': 1.0,
            'ram_percent': 2.0,
            'disk_free_bytes': 1000,
            'battery_percent': None,
            'battery_plugged': None,
        }
        doctor = {
            'sqlite': {'state': 'green', 'hint': 'ok'},
            'ollama': {'state': 'green', 'hint': 'up'},
            'disk': {'state': 'green', 'hint': 'free'},
            'queue': {'state': 'green', 'hint': 'ok'},
        }
        with patch.object(bae, 'health_summary_sync', return_value=bae.format_pc_status(status)), \
             patch.object(bae.system_ops, 'doctor', new=AsyncMock(return_value=doctor)):
            result = await bae.fulfill_phone_chat(
                'check my PC health',
                {
                    'text': 'Would you like to proceed with a general system health check? Please confirm.',
                    'provider': 'ollama',
                },
            )
        self.assertIn('PC health summary', result['text'])
        self.assertIn('CPU:', result['text'])
        self.assertNotIn('Please confirm', result['text'])
        self.assertIn('get_pc_status', result['bridge_auto']['executed'])

    async def test_fulfill_health_even_when_model_only_says_checking(self):
        status = {'cpu_percent': 3.0, 'ram_percent': 4.0, 'disk_free_bytes': 2000, 'battery_percent': None, 'battery_plugged': None}
        doctor = {
            'sqlite': {'state': 'green', 'hint': 'ok'},
            'ollama': {'state': 'green', 'hint': 'up'},
            'disk': {'state': 'green', 'hint': 'free'},
            'queue': {'state': 'green', 'hint': 'ok'},
        }
        with patch.object(bae, 'health_summary_sync', return_value=bae.format_pc_status(status)), \
             patch.object(bae.system_ops, 'doctor', new=AsyncMock(return_value=doctor)):
            result = await bae.fulfill_phone_chat(
                'check my PC health',
                {'text': 'I am checking your PC health now.', 'provider': 'ollama'},
            )
        self.assertIn('PC health summary', result['text'])
        self.assertIn('CPU: 3.0%', result['text'])
