"""Fail-closed security policy and exact-archive delivery. Standard library only."""
import argparse
import datetime as dt
import gzip
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

ROOT=Path(__file__).resolve().parents[2]
POLICY=ROOT/"infrastructure/security/exceptions.json"
TOOLS=json.loads((ROOT/"infrastructure/security/trivy-toolchain.json").read_text())
COMPONENTS={"backend":"backend","frontend":"frontend","fraud":"ai-service"}
ARCHES=("amd64","arm64")
class GateError(RuntimeError): pass

def digest(path):
    value=hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda:stream.read(1024*1024),b""): value.update(chunk)
    return value.hexdigest()

def save(path,value):
    path=Path(path);path.parent.mkdir(parents=True,exist_ok=True)
    path.write_text(json.dumps(value,indent=2)+"\n")

def load_policy(path=POLICY,today=None):
    today=today or dt.datetime.now(dt.timezone.utc).date()
    data=json.loads(Path(path).read_text())
    if data.get("schema_version")!=1 or not isinstance(data.get("exceptions"),list):raise GateError("Invalid exception policy")
    seen=set()
    for row in data["exceptions"]:
        required={"tool","kind","id","scope","target","package","installed","severity","owner","reason","evidence","created","expires"}
        if set(row)!=required or not all(isinstance(v,str) for v in row.values()):raise GateError("Invalid exception fields")
        if row["tool"] not in ("trivy","codeql") or row["kind"] not in ("vuln","config","sast"):raise GateError("Secrets cannot be excepted")
        if row["severity"] != "HIGH" or any(not row[key] or "*" in row[key] for key in ("id","scope","target","owner")):raise GateError("Exception must be exact and owned")
        if row["tool"]!="trivy" or row["kind"]!="vuln" or not re.fullmatch(r"image/fraud/(amd64|arm64)",row["scope"]) or row["target"]!="os/debian":raise GateError("Only reviewed fraud OS vulnerabilities may be excepted")
        if len(row["reason"].strip())<40 or not row["evidence"].startswith(("https://","docs/")):raise GateError("Exception needs justification/evidence")
        created=dt.date.fromisoformat(row["created"]);expires=dt.date.fromisoformat(row["expires"])
        if not created<=today<expires or not 0<(expires-created).days<=90:raise GateError("Expired/future/overlong exception")
        key=tuple(row[k] for k in ("tool","kind","id","scope","target","package","installed","severity"))
        if key in seen:raise GateError("Duplicate exception")
        seen.add(key)
    return data["exceptions"]

def trivy_findings(data,scope):
    if data.get("SchemaVersion")!=2 or "Results" not in data:raise GateError("Missing/unsupported Trivy report")
    findings=[]
    for result in data.get("Results") or []:
        target=result.get("Target")
        if scope.startswith("image/") and result.get("Class")=="os-pkgs":target="os/"+result.get("Type","")
        if not isinstance(target,str):raise GateError("Invalid scanner target")
        for field,kind,id_key in (("Vulnerabilities","vuln","VulnerabilityID"),("Misconfigurations","config","ID"),("Secrets","secret","RuleID")):
            for item in result.get(field) or []:
                if kind=="config" and item.get("Status") not in (None,"FAIL"):continue
                severity=item.get("Severity","").upper()
                if severity not in ("UNKNOWN","LOW","MEDIUM","HIGH","CRITICAL"):raise GateError("Unknown scanner severity")
                identifier=item.get(id_key)
                if not identifier:raise GateError("Missing finding identity")
                findings.append(dict(tool="trivy",kind=kind,id=identifier,scope=scope,target=target,
                    package=item.get("PkgName",""),installed=item.get("InstalledVersion",""),severity=severity,
                    fixed=item.get("FixedVersion","")))
    return findings

def codeql_findings(data,scope):
    if data.get("version")!="2.1.0" or not data.get("runs"):raise GateError("Missing/unsupported CodeQL SARIF")
    output=[]
    for run in data["runs"]:
        if "results" not in run:raise GateError("CodeQL results missing")
        for invocation in run.get("invocations",[]):
            if invocation.get("executionSuccessful") is False:raise GateError("CodeQL analysis failed")
        rules={}
        for tool in [run.get("tool",{}).get("driver",{}),*run.get("tool",{}).get("extensions",[])]:
            rules.update({rule["id"]:rule for rule in tool.get("rules",[])})
        for result in run["results"]:
            rule=rules.get(result.get("ruleId"),{});properties=rule.get("properties",{})
            score=properties.get("security-severity")
            if score is not None:
                try: number=float(score)
                except (TypeError,ValueError):raise GateError("Invalid CodeQL severity")
                if not 0<=number<=10:raise GateError("Invalid CodeQL severity")
                severity="CRITICAL" if number>=9 else "HIGH" if number>=7 else "MEDIUM" if number>=4 else "LOW"
            elif "security" in properties.get("tags",[]):raise GateError("Security query is missing a severity")
            else:severity="HIGH" if result.get("level",rule.get("defaultConfiguration",{}).get("level"))=="error" else "MEDIUM"
            locations=result.get("locations",[])
            if not locations or not result.get("ruleId"):raise GateError("Uncorrelated CodeQL finding")
            target=locations[0].get("physicalLocation",{}).get("artifactLocation",{}).get("uri","")
            if not target:raise GateError("Missing CodeQL location")
            output.append(dict(tool="codeql",kind="sast",id=result["ruleId"],scope=scope,target=target,package="",installed="",severity=severity,fixed=""))
    return output

def evaluate(findings,exceptions):
    keys=("tool","kind","id","scope","target","package","installed","severity")
    blocked=[];accepted=[]
    for finding in findings:
        if finding["kind"]=="secret":blocked.append(finding);continue
        if finding["severity"] not in ("HIGH","CRITICAL"):continue
        if finding["severity"]=="CRITICAL" or finding.get("fixed"):
            blocked.append(finding);continue
        match=next((row for row in exceptions if all(row[k]==finding[k] for k in keys)),None)
        if match:accepted.append({"id":finding["id"],"scope":finding["scope"],"expires":match["expires"],"owner":match["owner"]})
        else:blocked.append(finding)
    return blocked,accepted

def gate(data,kind,scope,output,policy=POLICY):
    findings=codeql_findings(data,scope) if kind=="codeql" else trivy_findings(data,scope)
    exceptions=load_policy(policy);blocked,accepted=evaluate(findings,exceptions)
    # Deliberately omit raw secret matches, source snippets and arbitrary scanner messages.
    summary={"schema_version":1,"scope":scope,"passed":not blocked,"findings":findings,"exceptions":accepted}
    save(output,summary)
    print(f"Security gate {scope}: {len(findings)} findings, {len(blocked)} blockers, {len(accepted)} exact exceptions")
    if blocked:raise GateError("High/critical or secret findings require remediation/review")
    return summary

def run(args):
    # Scanner progress contains package/DB metadata only; JSON reports never go to console.
    subprocess.run([str(x) for x in args],check=True)

def install(destination):
    system={"Darwin":"darwin","Linux":"linux"}.get(platform.system())
    arch={"arm64":"arm64","aarch64":"arm64","x86_64":"amd64","AMD64":"amd64"}.get(platform.machine())
    asset=TOOLS["assets"].get(f"{system}-{arch}")
    if not asset:raise GateError("Unsupported scanner platform")
    url=f"https://github.com/aquasecurity/trivy/releases/download/{TOOLS['version']}/{asset['file']}"
    with urllib.request.urlopen(url,timeout=120) as response:blob=response.read()
    if hashlib.sha256(blob).hexdigest()!=asset["sha256"]:raise GateError("Scanner checksum mismatch")
    import io
    with tarfile.open(fileobj=io.BytesIO(blob)) as archive:
        content=archive.extractfile("trivy").read()
    path=Path(destination);path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(content);path.chmod(0o755)
    print("Installed checksum-pinned Trivy "+TOOLS["version"])

def scanner_args(binary,cache):
    actual=subprocess.check_output([str(binary),"--version"],text=True).splitlines()[0]
    if actual!="Version: "+TOOLS["version"].lstrip("v"):raise GateError("Scanner version does not match policy")
    return [binary,"--cache-dir",cache,"--quiet","--timeout","20m"]

def source_scan(binary,cache,output):
    output=Path(output);output.mkdir(parents=True,exist_ok=True)
    # Respect Git ignores locally while including tracked files even if their names match ignore rules.
    # Thus real local datasets/secrets stay out, but accidentally committed secrets still get scanned.
    names=subprocess.check_output(["git","-C",str(ROOT),"ls-files","--cached","--others","--exclude-standard","-z"]).split(b"\0")
    with tempfile.TemporaryDirectory(prefix="securepay-source-scan-") as temporary:
        snapshot=Path(temporary)
        for raw in names:
            if not raw:continue
            relative=Path(os.fsdecode(raw));original=ROOT/relative
            if original.is_symlink():raise GateError("Review source symlinks before scanning")
            if not original.is_file():continue
            if relative.parts[:2] in (("ml","data"),("ml","artifacts")):continue
            target=snapshot/relative;target.parent.mkdir(parents=True,exist_ok=True);shutil.copyfile(original,target)
        common=scanner_args(binary,cache)
        rejected=False
        for kind,flags in (("filesystem",["fs","--scanners","vuln,secret","--include-dev-deps","--file-patterns",r"pip:requirements[^/]*\.txt$"]),("config",["config"])):
            report=output/(kind+".raw.json")
            run([*common,*flags,"--ignorefile","","--format","json","--output",report,snapshot])
            try:gate(json.loads(report.read_text()),"trivy",kind,output/(kind+".summary.json"))
            except GateError:rejected=True
        if rejected:raise GateError("Source security checks failed")

def scan_image(binary,cache,archive,component,arch,output):
    if component not in COMPONENTS or arch not in ARCHES:raise GateError("Invalid image selection")
    output=Path(output);output.mkdir(parents=True,exist_ok=True);archive=Path(archive)
    initial=digest(archive);scope=f"image/{component}/{arch}"
    common=scanner_args(binary,cache);report=output/(arch+".raw.json")
    run([*common,"image","--input",archive,"--ignorefile","","--scanners","vuln,secret","--image-config-scanners","misconfig,secret","--format","json","--output",report])
    summary=output/(arch+".summary.json")
    sbom=output/(arch+".sbom.json")
    run([*common,"image","--input",archive,"--ignorefile","","--format","cyclonedx","--output",sbom])
    inventory=json.loads(sbom.read_text())
    if inventory.get("bomFormat")!="CycloneDX" or not inventory.get("components"):raise GateError("Empty/unsupported image SBOM")
    gate(json.loads(report.read_text()),"trivy",scope,summary)
    if digest(archive)!=initial:raise GateError("Image changed during security checks")
    with tarfile.open(archive) as tar:
        manifest=json.load(tar.extractfile("manifest.json"))
        if len(manifest)!=1:raise GateError("Each scan must contain exactly one architecture image")
        config=tar.extractfile(manifest[0]["Config"]).read()
        image_id="sha256:"+hashlib.sha256(config).hexdigest()
        if json.loads(config).get("architecture")!=arch:raise GateError("Wrong archive architecture")
    compressed=output/(arch+".tar.gz")
    with archive.open("rb") as source,compressed.open("wb") as target:
        with gzip.GzipFile(fileobj=target,mode="wb",mtime=0,compresslevel=1) as zipped:shutil.copyfileobj(source,zipped)
    save(output/(arch+".binding.json"),{"schema_version":1,"component":component,"arch":arch,
        "source":os.environ.get("GITHUB_SHA","local"),"image_id":image_id,"archive_sha256":digest(compressed),
        "summary_sha256":digest(summary),"sbom_sha256":digest(sbom),"trivy":TOOLS["version"]})

def verify_bundles(directory,source):
    exceptions=load_policy();found=[]
    for component in COMPONENTS:
        folder=Path(directory)/("scanned-images-"+component)
        for arch in ARCHES:
            binding=json.loads((folder/(arch+".binding.json")).read_text())
            if binding.get("schema_version")!=1 or binding.get("component")!=component or binding.get("arch")!=arch or binding.get("source")!=source or binding.get("trivy")!=TOOLS["version"]:raise GateError("Uncorrelated image evidence")
            for suffix,key in (("tar.gz","archive_sha256"),("summary.json","summary_sha256"),("sbom.json","sbom_sha256")):
                path=folder/(arch+"."+suffix)
                if path.is_symlink() or digest(path)!=binding.get(key):raise GateError("Security artifact integrity mismatch")
            if not re.fullmatch(r"sha256:[0-9a-f]{64}",binding.get("image_id","")):raise GateError("Invalid image configuration identity")
            inventory=json.loads((folder/(arch+".sbom.json")).read_text())
            if inventory.get("bomFormat")!="CycloneDX" or not inventory.get("components"):raise GateError("Missing image inventory")
            summary=json.loads((folder/(arch+".summary.json")).read_text())
            if summary.get("schema_version")!=1 or summary.get("passed") is not True or summary.get("scope")!=f"image/{component}/{arch}":raise GateError("Image scan did not pass")
            blocked,_=evaluate(summary["findings"],exceptions)
            if blocked:raise GateError("Image no longer meets current security policy")
            found.append((component,arch,folder,binding))
    return found

def publish(directory):
    if os.environ.get("GITHUB_EVENT_NAME")!="push" or os.environ.get("GITHUB_REF")!="refs/heads/main":raise GateError("Publication requires a trusted main push")
    event=json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
    if event.get("repository",{}).get("fork") is not False:raise GateError("Fork publication denied")
    source=os.environ["GITHUB_SHA"];repo=os.environ["GITHUB_REPOSITORY"].lower()
    if not re.fullmatch(r"[0-9a-f]{40}",source) or not re.fullmatch(r"[a-z0-9][a-z0-9_.-]*/[a-z0-9][a-z0-9_.-]*",repo):raise GateError("Invalid publication identity")
    run_number=os.environ["GITHUB_RUN_NUMBER"];attempt=os.environ["GITHUB_RUN_ATTEMPT"]
    if not run_number.isdigit() or not attempt.isdigit():raise GateError("Invalid publication run")
    evidence=verify_bundles(directory,source) # Validate all six before the first push; never rebuild.
    for component,arch,folder,binding in evidence:
        run(["docker","load","--input",folder/(arch+".tar.gz")])
        info=json.loads(subprocess.check_output(["docker","image","inspect",binding["image_id"]],text=True))[0]
        if info["Id"]!=binding["image_id"] or info["Architecture"]!=arch:raise GateError("Loaded image differs from scanned image")
    for component,arch,folder,binding in evidence:
        for tag in (f"sha-{source}-{arch}",f"build-{run_number}-{attempt}-{arch}"):
            target=f"ghcr.io/{repo}-{component}:{tag}";run(["docker","tag",binding["image_id"],target]);run(["docker","push",target])
    for component in COMPONENTS:
        references=[f"ghcr.io/{repo}-{component}:sha-{source}-{arch}" for arch in ARCHES]
        run(["docker","buildx","imagetools","create","--tag",f"ghcr.io/{repo}-{component}:sha-{source}","--tag",f"ghcr.io/{repo}-{component}:build-{run_number}-{attempt}",*references])

def main():
    parser=argparse.ArgumentParser();sub=parser.add_subparsers(dest="command",required=True)
    install_parser=sub.add_parser("install");install_parser.add_argument("--dest",required=True)
    for name in ("source","image"):
        item=sub.add_parser(name);item.add_argument("--trivy",required=True);item.add_argument("--cache",required=True);item.add_argument("--output",required=True)
        if name=="image":
            item.add_argument("--archive",required=True);item.add_argument("--component",choices=COMPONENTS,required=True);item.add_argument("--arch",choices=ARCHES,required=True)
    item=sub.add_parser("gate");item.add_argument("--kind",choices=("codeql","trivy"),required=True);item.add_argument("--scope",required=True);item.add_argument("--report",required=True);item.add_argument("--output",required=True)
    for name in ("verify","publish"):
        item=sub.add_parser(name);item.add_argument("--directory",required=True)
    args=parser.parse_args()
    try:
        if args.command=="install":install(args.dest)
        elif args.command=="source":source_scan(args.trivy,args.cache,args.output)
        elif args.command=="image":scan_image(args.trivy,args.cache,args.archive,args.component,args.arch,args.output)
        elif args.command=="gate":gate(json.loads(Path(args.report).read_text()),args.kind,args.scope,args.output)
        elif args.command=="verify":verify_bundles(args.directory,os.environ["GITHUB_SHA"])
        else:publish(args.directory)
    except (GateError,KeyError,ValueError,OSError,subprocess.CalledProcessError) as error:
        # Never echo scanner raw matches, arbitrary report values or subprocess environment.
        print("Security validation failed ("+type(error).__name__+"); inspect the sanitized summary or local report")
        raise SystemExit(1) from None
if __name__=="__main__":main()
