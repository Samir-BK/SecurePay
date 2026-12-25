"""Policy regressions: no scanner, network, Docker or credentials required."""
import copy
import datetime as dt
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

ROOT=Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location("security_scan",ROOT/"infrastructure/security/scan.py")
scan=importlib.util.module_from_spec(spec);spec.loader.exec_module(scan)

class SecurityGates(unittest.TestCase):
    def finding(self,severity="HIGH",kind="vuln"):
        return dict(tool="trivy",kind=kind,id="CVE-example",scope="image/fraud/amd64",target="os/debian",package="library",installed="1.0",severity=severity,fixed="")
    def exception(self):
        today=dt.datetime.now(dt.timezone.utc).date()
        return {**{k:v for k,v in self.finding().items() if k!="fixed"},"owner":"maintainer","reason":"Temporary verified deployment-specific mitigation documented here.","evidence":"docs/security-scanning.md","created":str(today),"expires":str(today+dt.timedelta(days=30))}
    def policy(self,row):
        with tempfile.TemporaryDirectory() as tmp:
            path=Path(tmp)/"policy.json";path.write_text(json.dumps({"schema_version":1,"exceptions":[row]}))
            return scan.load_policy(path)
    def test_high_and_critical_block_without_exception(self):
        for severity in ("HIGH","CRITICAL"):
            self.assertEqual(len(scan.evaluate([self.finding(severity)],[])[0]),1)
    def test_medium_remains_visible_without_blocking(self):
        self.assertEqual(scan.evaluate([self.finding("MEDIUM")],[]),([],[]))
    def test_exact_exception_permits_only_original_package_version(self):
        policy=self.policy(self.exception())
        self.assertFalse(scan.evaluate([self.finding()],policy)[0])
        changed=self.finding();changed["installed"]="2.0"
        self.assertTrue(scan.evaluate([changed],policy)[0])
    def test_severity_escalation_is_not_excepted(self):
        self.assertTrue(scan.evaluate([self.finding("CRITICAL")],self.policy(self.exception()))[0])
    def test_newly_fixed_high_blocks_even_with_unexpired_exception(self):
        finding=self.finding();finding["fixed"]="1.1"
        self.assertTrue(scan.evaluate([finding],self.policy(self.exception()))[0])
    def test_critical_exception_is_never_valid(self):
        row=self.exception();row["severity"]="CRITICAL"
        with self.assertRaises(scan.GateError):self.policy(row)
    def test_exception_cannot_cover_code_or_other_images(self):
        for change in ({"scope":"image/backend/amd64"},{"tool":"codeql"},{"target":"os/alpine"}):
            row={**self.exception(),**change}
            with self.assertRaises(scan.GateError):self.policy(row)
    def test_secret_always_blocks_even_at_low_severity(self):
        self.assertTrue(scan.evaluate([self.finding("LOW","secret")],[])[0])
    def test_secret_exception_is_rejected(self):
        row=self.exception();row["kind"]="secret"
        with self.assertRaises(scan.GateError):self.policy(row)
    def test_expired_and_overlong_exceptions_are_rejected(self):
        for days in (0,91):
            row=self.exception();row["expires"]=str(dt.date.fromisoformat(row["created"])+dt.timedelta(days=days))
            with self.assertRaises(scan.GateError):self.policy(row)
    def test_wildcard_exceptions_are_rejected(self):
        row=self.exception();row["target"]="*"
        with self.assertRaises(scan.GateError):self.policy(row)
    def test_missing_trivy_report_fails_closed(self):
        with self.assertRaises(scan.GateError):scan.trivy_findings({},"filesystem")
    def test_secret_summaries_remove_match_content(self):
        report={"SchemaVersion":2,"Results":[{"Target":"file","Secrets":[{"RuleID":"token","Severity":"HIGH","Match":"DO_NOT_EXPOSE","Code":{"Lines":["secret"]}}]}]}
        findings=scan.trivy_findings(report,"filesystem")
        self.assertNotIn("DO_NOT_EXPOSE",json.dumps(findings));self.assertNotIn("Code",json.dumps(findings))
    def sarif(self,score="9.8"):
        return {"version":"2.1.0","runs":[{"tool":{"driver":{"rules":[{"id":"query","properties":{"security-severity":score,"tags":["security"]}}]}},"results":[{"ruleId":"query","locations":[{"physicalLocation":{"artifactLocation":{"uri":"source.py"}}}]}]}]}
    def test_codeql_security_score_drives_gate(self):
        findings=scan.codeql_findings(self.sarif(),"codeql/python")
        self.assertEqual(findings[0]["severity"],"CRITICAL");self.assertTrue(scan.evaluate(findings,[])[0])
    def test_codeql_failure_cannot_pass_as_empty_results(self):
        data=self.sarif();data["runs"][0]["results"]=[];data["runs"][0]["invocations"]=[{"executionSuccessful":False}]
        with self.assertRaises(scan.GateError):scan.codeql_findings(data,"codeql/python")
    def test_invalid_security_scores_fail_closed(self):
        for value in ("NaN","infinity","missing"):
            with self.assertRaises(scan.GateError):scan.codeql_findings(self.sarif(value),"codeql/python")
    def test_suppressed_codeql_finding_still_blocks(self):
        data=self.sarif();data["runs"][0]["results"][0]["suppressions"]=[{"kind":"external","status":"accepted"}]
        self.assertTrue(scan.evaluate(scan.codeql_findings(data,"codeql/python"),[])[0])
    def test_missing_image_evidence_prevents_any_docker_command(self):
        with tempfile.TemporaryDirectory() as tmp,patch.object(scan,"run") as run:
            with self.assertRaises(FileNotFoundError):scan.verify_bundles(tmp,"a"*40)
            run.assert_not_called()
    def test_publication_denied_for_pull_requests_before_loading_images(self):
        with patch.dict(scan.os.environ,{"GITHUB_EVENT_NAME":"pull_request","GITHUB_REF":"refs/pull/1/merge"}),patch.object(scan,"run") as run:
            with self.assertRaises(scan.GateError):scan.publish("unused")
            run.assert_not_called()
    def test_image_targets_do_not_depend_on_archive_filename(self):
        data={"SchemaVersion":2,"Results":[{"Target":"random.tar (alpine)","Class":"os-pkgs","Type":"alpine","Vulnerabilities":[{"VulnerabilityID":"CVE-example","Severity":"HIGH"}]}]}
        self.assertEqual(scan.trivy_findings(data,"image/backend/amd64")[0]["target"],"os/alpine")

    def bundles(self,root):
        for component in scan.COMPONENTS:
            folder=Path(root)/("scanned-images-"+component);folder.mkdir()
            for arch in scan.ARCHES:
                scan.save(folder/(arch+".summary.json"),{"schema_version":1,"scope":f"image/{component}/{arch}","passed":True,"findings":[]})
                scan.save(folder/(arch+".sbom.json"),{"bomFormat":"CycloneDX","components":[{"name":"example"}]})
                (folder/(arch+".tar.gz")).write_bytes(b"private-test-archive")
                scan.save(folder/(arch+".binding.json"),{"schema_version":1,"component":component,"arch":arch,"source":"a"*40,"image_id":"sha256:"+"b"*64,"trivy":scan.TOOLS["version"],"archive_sha256":scan.digest(folder/(arch+".tar.gz")),"summary_sha256":scan.digest(folder/(arch+".summary.json")),"sbom_sha256":scan.digest(folder/(arch+".sbom.json"))})
        return Path(root)/"scanned-images-backend"
    def test_all_six_architecture_bundles_are_required_and_validated(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.bundles(tmp);self.assertEqual(len(scan.verify_bundles(tmp,"a"*40)),6)
    def test_tampered_archive_or_sbom_cannot_publish(self):
        for suffix in ("tar.gz","sbom.json","summary.json"):
            with tempfile.TemporaryDirectory() as tmp:
                folder=self.bundles(tmp);(folder/("amd64."+suffix)).write_bytes(b"tampered")
                with self.assertRaises(scan.GateError):scan.verify_bundles(tmp,"a"*40)
    def test_wrong_commit_cannot_reuse_clean_image_evidence(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.bundles(tmp)
            with self.assertRaises(scan.GateError):scan.verify_bundles(tmp,"c"*40)
    def test_publication_rechecks_findings_even_if_summary_claims_pass(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=self.bundles(tmp);summary=folder/"amd64.summary.json"
            data=json.loads(summary.read_text());data["findings"]=[self.finding()];scan.save(summary,data)
            binding=folder/"amd64.binding.json";data=json.loads(binding.read_text());data["summary_sha256"]=scan.digest(summary);scan.save(binding,data)
            with self.assertRaises(scan.GateError):scan.verify_bundles(tmp,"a"*40)
    def test_invalid_inventory_is_not_accepted_as_sbom(self):
        with tempfile.TemporaryDirectory() as tmp:
            folder=self.bundles(tmp);sbom=folder/"amd64.sbom.json";scan.save(sbom,{"bomFormat":"CycloneDX","components":[]})
            binding=folder/"amd64.binding.json";data=json.loads(binding.read_text());data["sbom_sha256"]=scan.digest(sbom);scan.save(binding,data)
            with self.assertRaises(scan.GateError):scan.verify_bundles(tmp,"a"*40)

if __name__=="__main__":unittest.main()
