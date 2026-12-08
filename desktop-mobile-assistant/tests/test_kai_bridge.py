"""Tests for /api/kai-bridge — status, toggles, commands, and KGN books sync."""
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from fastapi.testclient import TestClient

from backend import config, db, kai_bridge, tools
from backend.main import app


TOKEN = 'k' * 32


class KaiBridgeTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        (self.root / 'backups').mkdir()
        self.patches = [
            patch.object(config, 'TOKEN', TOKEN),
            patch.object(config, 'WORKSPACE', self.root),
            patch.object(config, 'DB_PATH', self.root / 'assistant.db'),
            patch.object(config, 'BROWSER_PROFILE_DIR', self.root / 'browser'),
            patch.object(config, 'ALLOW_DESKTOP', True),
            patch.object(config, 'MCP_ENABLED', False),
            patch.object(config, 'SCREEN_COPILOT_ENABLED', False),
            patch.object(config, 'PUBLIC_BASE_URL', 'https://kaif.tail1a52c8.ts.net'),
        ]
        for p in self.patches:
            p.start()
        tools.stopped = False
        tools.control_enabled = False
        db.init()

    def tearDown(self):
        tools.stopped = False
        tools.control_enabled = False
        for p in reversed(self.patches):
            p.stop()
        self.tmp.cleanup()

    def client(self):
        return TestClient(app, base_url='http://testserver')

    def auth(self):
        return {'Authorization': f'Bearer {TOKEN}'}

    def test_bearer_required(self):
        with self.client() as c:
            self.assertEqual(c.get('/api/kai-bridge/status').status_code, 401)
            self.assertEqual(c.get('/api/kai-bridge/status', headers=self.auth()).status_code, 200)

    def test_status_payload(self):
        with self.client() as c:
            r = c.get('/api/kai-bridge/status', headers=self.auth())
            self.assertEqual(r.status_code, 200)
            body = r.json()
            self.assertTrue(body['ok'])
            self.assertEqual(body['brand'], 'KGN Furniture')
            self.assertEqual(body['tailscale_hint'], 'https://kaif.tail1a52c8.ts.net')
            self.assertIn('doctor', body)
            self.assertFalse(body['stopped'])

    def test_toggles_desktop_and_stop(self):
        with self.client() as c:
            h = self.auth()
            r = c.post('/api/kai-bridge/toggles', headers=h, json={'desktop_control': True})
            self.assertEqual(r.status_code, 200)
            self.assertTrue(r.json()['desktop_control'])
            self.assertTrue(tools.control_enabled)
            r = c.post('/api/kai-bridge/toggles', headers=h, json={'emergency_stop': True})
            self.assertEqual(r.status_code, 200)
            self.assertTrue(tools.stopped)
            self.assertFalse(tools.control_enabled)
            r = c.post('/api/kai-bridge/toggles', headers=h, json={'desktop_control': True})
            self.assertEqual(r.status_code, 403)
            r = c.post('/api/kai-bridge/toggles', headers=h, json={'reset_stop': True})
            self.assertEqual(r.status_code, 200)
            self.assertFalse(tools.stopped)

    def test_command_actions(self):
        with self.client() as c:
            h = self.auth()
            r = c.post('/api/kai-bridge/command', headers=h, json={'action': 'ping'})
            self.assertEqual(r.status_code, 200)
            self.assertTrue(r.json()['ok'])
            r = c.post('/api/kai-bridge/command', headers=h, json={'action': 'chat_escalate'})
            self.assertTrue(r.json()['escalate'])
            r = c.post('/api/kai-bridge/command', headers=h, json={'action': 'nope'})
            self.assertEqual(r.status_code, 400)

    def test_sync_excludes_personal_and_is_idempotent(self):
        books = {
            'version': 1,
            'leads': [
                {'id': 'lead1111111111111111111111111111', 'customer': 'Ravi', 'phone': '999', 'item': 'Sofa', 'status': 'new'},
            ],
            'orders': [
                {
                    'id': 'ord111111111111111111111111111111',
                    'customer': 'Ravi',
                    'item': 'Sofa set',
                    'amount': 10000,
                    'advance': 2000,
                    'status': 'ORDERED',
                    'phone': '999',
                },
            ],
            'materials': [
                {'id': 'mat111111111111111111111111111111', 'item': 'Teak', 'qty': 12, 'unit': 'cft', 'reorderLevel': 2},
            ],
            'vendorDues': [
                {'id': 'due111111111111111111111111111111', 'vendor': 'Wood Co', 'amount': 5000, 'paid': False},
            ],
            'money': [
                {'id': 'm1', 'scope': 'PERSONAL', 'amount': 50, 'direction': 'OUT', 'party': 'Lunch', 'note': '', 'at': 1},
                {'id': 'm2', 'scope': 'BUSINESS', 'amount': 100, 'direction': 'IN', 'party': 'Sale', 'note': '', 'at': 1},
            ],
            'personal_transactions': [{'id': 'p1', 'amount': 9}],
        }
        preview = kai_bridge.preview_sync(books)
        self.assertEqual(preview['brand'], 'KGN Furniture')
        self.assertGreaterEqual(preview['totals']['create'], 4)
        self.assertTrue(any('personal' in s or s.startswith('money:') for s in preview['skipped_personal']))
        self.assertNotIn('Sagar', str(preview))

        with self.client() as c:
            h = self.auth()
            r = c.post('/api/kai-bridge/sync/preview', headers=h, json={'books': books})
            self.assertEqual(r.status_code, 200)
            r = c.post('/api/kai-bridge/sync/apply', headers=h, json={'books': books})
            self.assertEqual(r.status_code, 200, r.text)
            body = r.json()
            self.assertTrue(body['ok'])
            self.assertIn('backup', body)
            self.assertGreaterEqual(body['applied']['create'], 4)
            # Idempotent second apply.
            r2 = c.post('/api/kai-bridge/sync/apply', headers=h, json={'books': books})
            self.assertEqual(r2.status_code, 200)
            self.assertGreaterEqual(r2.json()['applied']['unchanged'], 4)
            with db.connect() as con:
                leads = [dict(x) for x in con.execute('SELECT * FROM biz_leads')]
                personal = list(con.execute('SELECT * FROM personal_transactions'))
            self.assertEqual(len(leads), 1)
            self.assertEqual(leads[0]['customer_name'], 'Ravi')
            self.assertEqual(leads[0]['id'], 'lead1111111111111111111111111111')
            # personal tables untouched by sync apply path
            self.assertEqual(personal, [])

    def test_sync_blocked_when_stopped(self):
        tools.stopped = True
        with self.assertRaises(PermissionError):
            kai_bridge.apply_sync({'leads': [{'id': 'x' * 32, 'customer': 'A', 'status': 'new'}]})

    def test_mcp_toggle_respects_env(self):
        with self.client() as c:
            r = c.post('/api/kai-bridge/toggles', headers=self.auth(), json={'mcp_enabled': True})
            self.assertEqual(r.status_code, 403)

    def test_research_endpoint_returns_sources(self):
        fake = {
            'ok': True,
            'answer': 'Narendra Modi is the current prime minister of India.',
            'sources': [
                {'title': 'PM India', 'url': 'https://www.pmindia.gov.in/'},
            ],
            'offline': False,
        }
        with patch.object(kai_bridge, '_phone_research', return_value=fake):
            with self.client() as c:
                r = c.post(
                    '/api/kai-bridge/research',
                    headers=self.auth(),
                    json={'query': 'who is the current prime minister of India'},
                )
                self.assertEqual(r.status_code, 200, r.text)
                body = r.json()
                self.assertTrue(body['ok'])
                self.assertIn('Modi', body['answer'])
                self.assertEqual(body['sources'][0]['url'], 'https://www.pmindia.gov.in/')
                unauth = c.post('/api/kai-bridge/research', json={'query': 'news today'})
                self.assertEqual(unauth.status_code, 401)


if __name__ == '__main__':
    unittest.main()
