"""Offline guardrails for trusted publication and runtime boundaries; no deployment."""
from pathlib import Path
import re
import unittest
import yaml
ROOT = Path(__file__).resolve().parents[2]

class ContainerContracts(unittest.TestCase):
    def test_external_actions_are_immutable_and_checkouts_do_not_persist_tokens(self):
        workflow = yaml.safe_load((ROOT / '.github/workflows/ci.yml').read_text())
        for job in workflow['jobs'].values():
            for step in job.get('steps', []):
                if 'uses' in step:
                    self.assertRegex(step['uses'], r'^[^@]+@[0-9a-f]{40}$')
                    if step['uses'].startswith('actions/checkout@'):
                        self.assertIs(step['with']['persist-credentials'], False)
    def test_package_write_is_gated_on_all_validation_and_trusted_main_push(self):
        workflow = yaml.safe_load((ROOT / '.github/workflows/ci.yml').read_text())
        self.assertEqual(workflow['permissions'], {'contents':'read'})
        events = workflow.get('on', workflow.get(True))
        self.assertNotIn('pull_request_target', events)
        publish = workflow['jobs']['publish']
        self.assertEqual(publish['if'], "github.event_name == 'push' && github.ref == 'refs/heads/main' && github.event.repository.fork == false")
        self.assertEqual(set(publish['needs']), {'backend','frontend','fraud','offline-ml','containers','source-security','codeql','image-security','monitoring-security'})
        self.assertEqual(publish['permissions'], {'contents':'read','packages':'write'})
        for name,job in workflow['jobs'].items():
            if name != 'publish':
                self.assertNotIn('packages', job.get('permissions', {}))
                self.assertNotIn('secrets.', str(job))
        steps = str(publish['steps'])
        self.assertNotIn('build-push-action', steps)
        self.assertIn('scan.py verify', steps)
        self.assertIn('scan.py publish', steps)
        self.assertIn('actions/download-artifact@', steps)
        self.assertEqual(workflow['jobs']['codeql']['permissions'], {'contents':'read','security-events':'write','actions':'read'})
    def test_dependency_updates_cover_all_deployable_and_validation_ecosystems(self):
        data=yaml.safe_load((ROOT/'.github/dependabot.yml').read_text())
        actual={(row['package-ecosystem'],row['directory']) for row in data['updates']}
        expected={('maven','/backend'),('npm','/frontend'),('github-actions','/')}
        expected.update(('pip',directory) for directory in ('/ai-service','/ml','/infrastructure'))
        expected.add(('docker','/infrastructure/monitoring/grafana'))
        expected.add(('docker','/infrastructure/monitoring/prometheus'))
        expected.update(('docker',directory) for directory in ('/backend','/frontend','/ai-service'))
        self.assertEqual(actual,expected)
        self.assertTrue(all(row['schedule']['interval']=='weekly' for row in data['updates']))
    def test_dockerfiles_have_pinned_multistage_nonroot_health_boundaries(self):
        for component in ('backend','frontend','ai-service'):
            text = (ROOT / component / 'Dockerfile').read_text()
            stages = re.findall(r'^FROM (.+)', text, re.M)
            self.assertGreaterEqual(len(stages), 2)
            self.assertTrue(all(re.search(r'@sha256:[0-9a-f]{64}', stage) for stage in stages))
            self.assertRegex(text, r'(?m)^USER (?!root|0)(?:[0-9]+:[0-9]+)')
            self.assertIn('HEALTHCHECK', text)
            self.assertNotIn('COPY .env', text)
        self.assertIn('!src/main/**', (ROOT/'backend/.dockerignore').read_text())
        self.assertNotIn('!models', (ROOT/'ai-service/.dockerignore').read_text())
    def test_nginx_keeps_api_path_and_http_only_cookies_without_forwarded_trust(self):
        text=(ROOT/'frontend/docker/nginx.conf').read_text()
        self.assertIn('proxy_pass http://backend_api;', text)
        self.assertIn('server backend:8080 resolve;',text)
        self.assertIn('location /api/',text)
        self.assertIn('location /actuator/ { return 404; }',text)
        self.assertIn('proxy_set_header X-Forwarded-For "";',text)
        self.assertNotIn('proxy_hide_header Set-Cookie',text)
        self.assertIn('try_files $uri $uri/ /index.html',text)
    def test_base_compose_preserves_dev_ports_and_container_override_holds_secrets(self):
        base=yaml.safe_load((ROOT/'compose.yaml').read_text())
        self.assertIn('127.0.0.1:5434:5432',base['services']['postgres']['ports'])
        # Compose-specific merge tags are validated by docker compose config in the smoke harness.
        text=(ROOT/'compose.container.yaml').read_text()
        self.assertIn('TRANSFER_ASYNC_ENABLED: "false"',text)
        self.assertIn('DB_PASSWORD_FILE: /run/secrets/financial_runtime_password',text)
        backend=text.split('  backend:',1)[1].split('  frontend:',1)[0]
        self.assertNotIn('DB_MIGRATION_PASSWORD',backend)
        self.assertIn('read_only: true',backend)

if __name__ == '__main__': unittest.main()
