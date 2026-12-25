from pathlib import Path
import json
import re
import unittest
import yaml
ROOT=Path(__file__).resolve().parents[2]

class MonitoringContracts(unittest.TestCase):
    def test_internal_scrapers_and_authenticated_loopback_grafana(self):
        data=yaml.safe_load((ROOT/'compose.monitoring.yaml').read_text());services=data['services']
        self.assertNotIn('ports',services['prometheus'])
        self.assertEqual(data['networks']['monitoring'],{'internal':True})
        self.assertTrue(all(port.startswith('127.0.0.1:') for port in services['grafana']['ports']))
        self.assertEqual(services['grafana']['environment']['GF_AUTH_ANONYMOUS_ENABLED'],'false')
        self.assertIn('GF_SECURITY_ADMIN_PASSWORD__FILE',services['grafana']['environment'])
        for name in ('prometheus','grafana'):
            self.assertEqual(services[name]['build'],'./infrastructure/monitoring/'+name)
            dockerfile=(ROOT/services[name]['build']/'Dockerfile').read_text()
            bases=re.findall(r'^FROM .*$',dockerfile,re.M)
            self.assertTrue(bases)
            for base in bases:self.assertRegex(base,r'@sha256:[0-9a-f]{64}')
            self.assertRegex(dockerfile,r'git fetch [^\n]* [0-9a-f]{40}\b')
            self.assertTrue(services[name]['read_only']);self.assertEqual(services[name]['cap_drop'],['ALL'])
            self.assertEqual(services[name]['profiles'],['monitoring'])
    def test_only_the_rebuilt_plugin_may_load_unsigned(self):
        data=yaml.safe_load((ROOT/'compose.monitoring.yaml').read_text())
        self.assertEqual(data['services']['grafana']['environment']['GF_PLUGINS_ALLOW_LOADING_UNSIGNED_PLUGINS'],'prometheus')
    def test_scrape_credentials_are_file_only_and_dashboard_queries_are_real(self):
        data=yaml.safe_load((ROOT/'infrastructure/monitoring/prometheus.yml').read_text())
        targets={job['job_name']:job for job in data['scrape_configs']}
        for name in ('securepay-backend','securepay-fraud'):
            self.assertEqual(targets[name]['authorization'],{'type':'Bearer','credentials_file':'/run/secrets/metrics_scrape_token'})
        paths=list((ROOT/'infrastructure/monitoring/grafana/dashboards').glob('*.json'))
        self.assertEqual(len(paths),3)
        for path in paths:
            dashboard=json.loads(path.read_text());self.assertTrue(dashboard['panels']);self.assertFalse(dashboard['editable'])
            for panel in dashboard['panels']:
                self.assertEqual(panel['datasource']['uid'],'securepay-prometheus')
                self.assertNotRegex(panel['targets'][0]['expr'],r'customer|account_id|payment_id|correlation_id')
