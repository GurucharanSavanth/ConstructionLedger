import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFile, writeFile, mkdir, mkdtemp, rm } from 'node:fs/promises';
import { join } from 'node:path';
import { packSnapshot, unpackSnapshot, archiveFormatTest, emptyState } from './convert-legacy-archive.mjs';
import { mapLegacy, convertArchive, convertFile, decryptNative, encryptNative, MAX_INPUT } from './convert-legacy.mjs';

const password='fixture-password-123',nativePassword='native-fixture-password-123',now=1767312000000;
const digest=bytes=>createHash('sha256').update(bytes).digest('hex');
const evidence=new URL('../../.tools/native-migration/evidence/release-v3/converter-20261015/',import.meta.url);
function fixture() {
    const state=emptyState(); state.project.name='Converter differential'; state.project.budget=200000;
    const cost=state.settings.costCatalog.find(x=>x.type==='detail');
    state.contracts.push({id:'contract1',title:'Contract',amount:20000,date:'2026-01-02',vendor:' Vendor ',work:'Custom stage',substage:'Substage',place:'Ground',costDetailId:cost.id});
    state.plans.push({id:'plan1',title:'Instalment',amount:9000,due:'2026-02-02',contractId:'contract1',vendor:'vendor',remind:3,work:'Custom stage',substage:'Substage',place:'Ground',costDetailId:cost.id});
    state.bills.push({id:'bill1',title:'Invoice',total:11120,date:'2026-01-02',vendor:'Vendor',invoice:'INV-42',extras:1120,work:'Custom stage',substage:'Substage',place:'Ground',costDetailId:cost.id,lines:[{label:'Bricks',mode:'amount',directAmountPaise:5000,value:5000,quantityUnitId:'piece',unitId:'piece',costNature:'Material'},{label:'Labour',mode:'amount',directAmountPaise:5000,value:5000,costNature:'Labour'}]});
    state.payments.push({id:'pay1',amount:4000,date:'2026-01-03',planId:'plan1',vendor:'vendor',reference:'REF-1'});
    state.allocations.push({id:'alloc1',paymentId:'pay1',billId:'bill1',amount:1500},{id:'alloc2',paymentId:'pay1',billId:'bill1',amount:2500});
    state.entries.push({id:'entry1',title:'Work note',date:'2026-01-02',notes:'Checked'});
    state.audit.push({id:'audit1',targetId:'bill1',type:'CREATE',at:'2026-01-02T00:00:00.000Z'});
    const sub=state.settings.costCatalog.find(x=>x.id===cost.parentId);
    for(const item of [...state.contracts,...state.plans,...state.bills]) Object.assign(item,{costSubheadId:sub.id,costHeadId:sub.parentId});
    const bytes=Buffer.from('%PDF-1.4\nconverter fixture\n');
    state.files.push({id:'pdf1',name:'Receipt 中文.pdf',type:'application/pdf',size:bytes.length,sha256:digest(bytes),importedAt:'2026-01-02T00:00:00.000Z',linkId:'bill1',category:'Receipts',revision:'v1'});
    return {state,assets:[{id:'pdf1',blob:new Blob([bytes],{type:'application/pdf'})}]};
}
const archive=async f=>Buffer.from(await (await packSnapshot(f.state,f.assets,password)).arrayBuffer());

function centralEntries(zip) {
    const end=zip.length-22, count=zip.readUInt16LE(end+10), entries=new Map();
    let pos=zip.readUInt32LE(end+16);
    for(let i=0;i<count;i++) {
        assert.equal(zip.readUInt32LE(pos),0x02014b50);
        const len=zip.readUInt16LE(pos+28),extra=zip.readUInt16LE(pos+30),comment=zip.readUInt16LE(pos+32);
        entries.set(zip.toString('utf8',pos+46,pos+46+len),pos); pos+=46+len+extra+comment;
    }
    return entries;
}

test('aliased encrypted ZIP entries are rejected before conversion',async()=> {
    const f=fixture(); f.state.files.push({...f.state.files[0],id:'pdf2'}); f.assets.push({id:'pdf2',blob:f.assets[0].blob});
    const entries=archiveFormatTest.zipParse(await archive(f)),header=JSON.parse(entries.get('header.json'));
    header.objects[1].iv=header.objects[0].iv;
    entries.set('header.json',Buffer.from(JSON.stringify(header)));
    const zip=Buffer.from(await archiveFormatTest.zipCreate(entries).arrayBuffer()),cd=centralEntries(zip);
    const first=cd.get('objects/pdf1.enc'),second=cd.get('objects/pdf2.enc');
    zip.writeUInt32LE(zip.readUInt32LE(first+42),second+42);
    zip.writeUInt32LE(zip.readUInt32LE(first+16),second+16);
    await assert.rejects(convertArchive(zip,password,nativePassword,now),/overlap/i);
});

test('separate encrypted entries with identical document bytes still convert',async()=> {
    const f=fixture(); f.state.files.push({...f.state.files[0],id:'pdf2'}); f.assets.push({id:'pdf2',blob:f.assets[0].blob});
    const result=await convertArchive(await archive(f),password,nativePassword,now);
    const zip=archiveFormatTest.zipParse(decryptNative(result.encrypted,nativePassword));
    assert.deepEqual(Buffer.from(zip.get('files/pdf1')),Buffer.from(zip.get('files/pdf2')));
    assert.equal(result.manifest.files.length,2);
});

test('partially overlapping local records are rejected and adjacent empty entries remain valid',async()=> {
    const payload=Buffer.from('same content');
    const inner=Buffer.from(await archiveFormatTest.zipCreate([['inner',payload]]).arrayBuffer());
    const innerRecord=inner.subarray(0,inner.readUInt32LE(inner.length-6));
    const zip=Buffer.from(await archiveFormatTest.zipCreate([['outer',innerRecord],['inner',payload]]).arrayBuffer());
    const cd=centralEntries(zip),outerLocal=zip.readUInt32LE(cd.get('outer')+42);
    const outerBody=outerLocal+30+zip.readUInt16LE(outerLocal+26)+zip.readUInt16LE(outerLocal+28);
    zip.writeUInt32LE(outerBody,cd.get('inner')+42);
    assert.throws(()=>archiveFormatTest.zipParse(zip),/overlap/i);
    const normal=Buffer.from(await archiveFormatTest.zipCreate([['empty-a',Buffer.alloc(0)],['empty-b',Buffer.alloc(0)],['a',payload],['b',payload]]).arrayBuffer());
    const parsed=archiveFormatTest.zipParse(normal);
    assert.equal(parsed.size,4); assert.deepEqual(Buffer.from(parsed.get('a')),Buffer.from(parsed.get('b')));
});

test('unpacker rejects repeated object references that exceed the plaintext budget before retaining assets',async()=> {
    const f=fixture(),payload=Buffer.alloc(1024*1024,65),sha=digest(payload);
    f.state.files=[{...f.state.files[0],id:'asset0',name:'Asset.bin',type:'application/octet-stream',size:payload.length,sha256:sha}];
    f.assets=[{id:'asset0',blob:new Blob([payload])}];
    const entries=archiveFormatTest.zipParse(await archive(f)),header=JSON.parse(entries.get('header.json'));
    const template=header.objects[0];
    f.state.files=Array.from({length:65},(_,i)=>({...f.state.files[0],id:`asset${i}`}));
    header.objects=f.state.files.map(meta=>({...template,id:meta.id}));
    const plain=Buffer.from(JSON.stringify(f.state)),key=await archiveFormatTest.keyFor(password,archiveFormatTest.fromB64(header.salt));
    const encrypted=await archiveFormatTest.encrypt(plain,key);
    header.database={iv:encrypted.iv,sha256:digest(plain)}; entries.set('state.enc',encrypted.bytes);
    entries.set('header.json',Buffer.from(JSON.stringify(header)));
    const zip=await archiveFormatTest.zipCreate(entries); let retained=0;
    await assert.rejects(unpackSnapshot(zip,password,()=>retained++),/plaintext.*limit/i);
    assert.equal(retained,0);
});

test('complex fixture preserves native mapping, grouped settlements, evidence and encrypted output',async()=> {
    const f=fixture(),input=await archive(f),result=await convertArchive(input,password,nativePassword,now),r=result.records;
    assert.equal(r.expenses[0].amountPaise,11120); assert.equal(r.expenses[0].invoiceNumber,'INV-42');
    assert.deepEqual(r.expense_lines.map(l=>l.amountPaise),[5560,5560]); assert.equal(r.expense_lines[0].quantityUnit,'piece');
    assert.equal(r.payment_allocations.length,1); assert.equal(r.payment_allocations[0].amountPaise,4000);
    assert.equal(r.import_records.filter(x=>x.source==='BuildLedgerWeb/allocation').length,2);
    assert.equal(r.payments[0].instalmentId,'legacy:plan:plan1'); assert.equal(r.attachments[0].id,'pdf1');
    assert.equal(r.attachment_links[0].expenseId,'legacy:bill:bill1'); assert.equal(r.reminders[0].leadDays,3);
    assert.equal(r.commitments[0].amountPaise,20000); assert.equal(r.audit_records[0].createdAt,now);
    assert.equal(r.expenses[0].amountPaise-r.payment_allocations[0].amountPaise,7120);
    assert.equal(r.payments[0].amountPaise-r.payment_allocations[0].amountPaise,0);
    assert.equal(r.instalments[0].amountPaise-r.payments[0].amountPaise,5000);
    const zip=archiveFormatTest.zipParse(decryptNative(result.encrypted,nativePassword));
    assert.equal(digest(zip.get('records.json')),result.manifest.recordsSha256);
    assert.equal(digest(zip.get('files/pdf1')),f.state.files[0].sha256);
    await mkdir(evidence,{recursive:true}); await writeFile(new URL('complex-legacy.zip',evidence),input); await writeFile(new URL('complex-native.blbackup',evidence),result.encrypted); await writeFile(new URL('complex-expected.json',evidence),JSON.stringify(r));
    await writeFile(new URL('complex-receipt.json',evidence),JSON.stringify({timestamp:new Date().toISOString(),counts:result.manifest.counts,sha256:digest(result.encrypted),syntheticOnly:true}));
});

test('state below and above 6 MiB with multiple files above 12 MiB converts without device heap limit changes',async()=> {
    for(const count of [4900,6200]) {
        const f=fixture(); f.state.entries=Array.from({length:count},(_,i)=>({id:`entry${i}`,date:'2026-01-02',title:'Synthetic work',notes:'x'.repeat(1024)}));
        const files=[Buffer.alloc(13*1024*1024,65),Buffer.alloc(13*1024*1024,66)];
        f.state.files=files.map((b,i)=>({id:`large${i}`,name:`Large ${i}.bin`,type:'application/octet-stream',size:b.length,sha256:digest(b),importedAt:'2026-01-02T00:00:00Z'})); f.assets=files.map((b,i)=>({id:`large${i}`,blob:new Blob([b])}));
        const stateBytes=Buffer.byteLength(JSON.stringify(f.state)); assert.equal(stateBytes>6*1024*1024,count===6200);
        const input=await archive(f),result=await convertArchive(input,password,nativePassword,now);
        assert.equal(result.records.activity_entries.length,count); assert.equal(result.manifest.files.length,2);
        const zip=archiveFormatTest.zipParse(decryptNative(result.encrypted,nativePassword)); for(let i=0;i<2;i++) assert.equal(digest(zip.get(`files/large${i}`)),digest(files[i]));
        await writeFile(new URL(`large-${count}-native.blbackup`,evidence),result.encrypted);
        await writeFile(new URL(`large-${count}-receipt.json`,evidence),JSON.stringify({stateBytes,inputBytes:input.length,outputBytes:result.encrypted.length,counts:result.manifest.counts,sha256:digest(result.encrypted),recorded:11120,paid:4000,outstanding:7120,syntheticOnly:true}));
    }
});

test('wrong password, damaged ciphertext, truncated ZIP, unsupported header and hash mismatch are rejected',async()=> {
    const input=await archive(fixture()); await assert.rejects(convertArchive(input,'wrong-password',nativePassword));
    await assert.rejects(convertArchive(input.subarray(0,input.length-25),password,nativePassword));
    const original=archiveFormatTest.zipParse(input);
    for(const change of ['cipher','version','kdf','hash','duplicate-path','extra']) {
        const entries=new Map([...original].map(([k,v])=>[k,Buffer.from(v)])),header=JSON.parse(entries.get('header.json'));
        if(change==='cipher') entries.get('state.enc')[0]^=1;
        if(change==='version') header.format=99;
        if(change==='kdf') header.iterations=1;
        if(change==='hash') header.objects[0].sha256='0'.repeat(64);
        if(change==='extra') entries.set('unknown.bin',Buffer.from('x'));
        entries.set('header.json',Buffer.from(JSON.stringify(header)));
        const values=[...entries]; if(change==='duplicate-path') values.push(['state.enc',entries.get('state.enc')]);
        const modified=Buffer.from(await archiveFormatTest.zipCreate(values).arrayBuffer()); await assert.rejects(convertArchive(modified,password,nativePassword),change);
    }
});

test('duplicate records, orphan parents, cycles, unsupported state and overallocations fail before output',()=> {
    for(const change of ['duplicate','parent','cycle','version','currency','allocation','schedule','date','money']) {
        const {state}=fixture();
        if(change==='duplicate') state.bills.push({...state.bills[0]});
        if(change==='parent') state.files[0].parentId='missing';
        if(change==='cycle') state.files[0].parentId=state.files[0].id;
        if(change==='version') state.schema=2;
        if(change==='currency') state.project.currency='USD';
        if(change==='allocation') state.allocations[0].amount=20000;
        if(change==='schedule') state.plans[0].amount=20001;
        if(change==='date') state.bills[0].date='2026-02-30';
        if(change==='money') state.bills[0].total=Number.MAX_SAFE_INTEGER+1;
        assert.throws(()=>mapLegacy(state,now),undefined,change);
    }
});

test('proportional near safe integer boundary stays exact',()=> {
    const {state}=fixture(); state.bills[0].total=Number.MAX_SAFE_INTEGER; state.bills[0].lines[0].value=4503599627370495; state.bills[0].lines[1].value=4503599627370496;
    const r=mapLegacy(state,now); assert.deepEqual(r.expense_lines.map(x=>x.amountPaise),[4503599627370495,4503599627370496]);
});

test('multi-frame Unicode envelope rejects wrong password, tag changes, header changes and reordering',()=> {
    const bytes=Buffer.alloc(2*1024*1024+17,65),unicode='κλειδί-密码-😀-123',encrypted=encryptNative(bytes,unicode);
    assert.deepEqual(decryptNative(encrypted,unicode),bytes); assert.throws(()=>decryptNative(encrypted,password)); assert.throws(()=>decryptNative(encrypted.subarray(0,-1),unicode));
    for(const offset of [28,44,44+1024*1024]) { const bad=Buffer.from(encrypted); bad[offset]^=1; assert.throws(()=>decryptNative(bad,unicode)); }
    const bad=Buffer.from(encrypted),a=Buffer.from(bad.subarray(44,44+1024*1024+16)); bad.copy(bad,44,44+1024*1024+16,44+2*(1024*1024+16)); a.copy(bad,44+1024*1024+16); assert.throws(()=>decryptNative(bad,unicode));
    assert.throws(()=>encryptNative(bytes,'broken-\ud800-password'));
});

test('file conversion preserves source and refuses existing destination; failures publish no plaintext',async()=> {
    await mkdir(evidence,{recursive:true});
    const dir=await mkdtemp(new URL('converter-test-',evidence));
    try { const source=join(dir,'source.zip'),destination=join(dir,'output.blbackup'),input=await archive(fixture()); await writeFile(source,input); await writeFile(destination,'existing'); await assert.rejects(convertFile(source,destination,password,nativePassword),{code:'EEXIST'}); assert.equal(await readFile(destination,'utf8'),'existing'); assert.deepEqual(await readFile(source),input); const missing=join(dir,'failed.blbackup'); await assert.rejects(convertFile(source,missing,'wrong-password',nativePassword)); await assert.rejects(readFile(missing),{code:'ENOENT'}); assert.deepEqual(await readFile(source),input); await assert.rejects(convertArchive(Buffer.alloc(MAX_INPUT+1),password,nativePassword),/64 MiB/); }
    finally { await rm(dir,{recursive:true,force:true}); }
});



test('planning notes and calculation evidence are preserved in schema5',async()=> {
    const f=fixture();
    f.state.contracts[0].notes='Agreed labour rate';
    f.state.contracts[0].calculation={mode:'calculated',qty:'200',rate:'1',unitId:'piece',quantityUnitId:'piece',multiplier:'1'};
    f.state.plans[0].notes='Inspect before payment';
    const input=await archive(f),result=await convertArchive(input,password,nativePassword,now);
    await mkdir(evidence,{recursive:true});
    await writeFile(new URL('planning-metadata-legacy.zip',evidence),input);
    await writeFile(new URL('planning-metadata-native.blbackup',evidence),result.encrypted);
    assert.equal(result.manifest.schema,5);
    assert.equal(result.records.commitments[0].note,'Agreed labour rate');
    assert.equal(JSON.parse(result.records.commitments[0].calculationJson).quantity,'200');
    assert.equal(result.records.instalments[0].note,'Inspect before payment');
});

test('a file with a blank or wrong type is converted as an opaque original with its exact bytes',async()=> {
    const f=fixture(),webp=Buffer.from('RIFF0000WEBPsynthetic');
    f.state.files[0].type='';
    f.state.files.push({...f.state.files[0],id:'tile',name:'tile.jpg',type:'image/jpeg',size:webp.length,sha256:digest(webp)}); f.assets.push({id:'tile',blob:new Blob([webp])});
    f.state.files.push({...f.state.files[0],id:'pdf2',type:'application/pdf'}); f.assets.push({id:'pdf2',blob:f.assets[0].blob});
    const result=await convertArchive(await archive(f),password,nativePassword,now),zip=archiveFormatTest.zipParse(decryptNative(result.encrypted,nativePassword));
    const saved=JSON.parse(Buffer.from(zip.get('records.json')).toString()).attachments;
    assert.deepEqual(saved.map(x=>x.mimeType),['application/octet-stream','application/octet-stream','application/pdf']);
    assert.deepEqual(Buffer.from(zip.get('files/tile')),webp);
    assert.equal(JSON.parse(result.records.import_records.find(x=>x.id==='legacy:file:tile').originalJson).type,'image/jpeg');
});

test('plans that do not fit their contract are refused by name',()=> {
    const {state}=fixture(); state.payments=[]; state.allocations=[];
    state.plans[0].vendor='Suresh'; state.plans.push({id:'plan2',title:'Second',amount:15000,due:'2026-03-02',contractId:'contract1'});
    assert.throws(()=>mapLegacy(state,now),{message:'Plan Instalment is for Suresh but its contract Contract is for Vendor.\nThe plans of contract Contract add up to ₹240.00, more than its ₹200.00.\nCorrect this in the web app and export again.'});
    state.plans[0].vendor=' VENDOR '; state.plans[1].cancelled=true;
    assert.equal(mapLegacy(state,now).instalments.length,2);
});

test('contract calculations the web accepts are written so the phone can read them',async()=> {
    const f=fixture(); f.state.contracts[0].amount=2000000;
    f.state.contracts[0].calculation={mode:'calculated',qty:'200',rate:'1,00',unitId:'piece',multiplier:'1'};
    const grouped=(await convertArchive(await archive(f),password,nativePassword,now)).records.commitments[0];
    assert.equal(JSON.parse(grouped.calculationJson).rate,'100'); assert.equal(grouped.amountPaise,2000000);
    f.state.contracts[0].calculation={mode:'amount',directAmountPaise:2000000};
    const direct=(await convertArchive(await archive(f),password,nativePassword,now)).records;
    assert.equal(direct.commitments[0].calculationJson,''); assert.equal(direct.commitments[0].amountPaise,2000000);
    assert.equal(JSON.parse(direct.import_records.find(x=>x.id==='legacy:contract:contract1').originalJson).calculation.directAmountPaise,2000000);
    f.state.contracts[0].calculation={mode:'calculated',qty:'100',rate:'1'};
    assert.throws(()=>mapLegacy(f.state,now),/Calculated commitment does not reconcile/);
});
