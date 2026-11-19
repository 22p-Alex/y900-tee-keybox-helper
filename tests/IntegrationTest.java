package local.teehelper;

import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.security.cert.X509Certificate;

public final class IntegrationTest {
    interface Checked { void run() throws Exception; }
    static int count;
    static void reject(String name, Checked test) throws Exception {
        try { test.run(); } catch (Exception expected) { count++; System.out.println("PASS " + name); return; }
        throw new AssertionError("unexpectedly accepted " + name);
    }
    static void yes(boolean value, String name) {
        if (!value) throw new AssertionError(name);count++;System.out.println("PASS " + name);
    }
    public static void main(String[] args) throws Exception {
        File dir = new File(args[0]);
        byte[] old = Updater.read(new File(dir,"old.xml"));
        byte[] candidate = Updater.read(new File(dir,"new.xml"));
        Document parsed = Updater.parse(candidate);
        long now = System.currentTimeMillis();
        List<X509Certificate> chain = Updater.validateKey(Updater.key(parsed,"ecdsa"),"EC",now);
        yes(chain.size()==3,"valid EC chain and SEC1 private key");
        reject("expired certificate",()->Updater.validateKey(Updater.key(parsed,"ecdsa"),"EC",now+200*Updater.DAY));
        reject("not-yet-valid certificate",()->Updater.validateKey(Updater.key(parsed,"ecdsa"),"EC",0));
        reject("wrong private key",()->Updater.validateKey(Updater.key(Updater.parse(Updater.read(new File(dir,"mismatch.xml"))),"ecdsa"),"EC",now));
        reject("bad chain linkage",()->Updater.validateKey(Updater.key(Updater.parse(Updater.read(new File(dir,"bad-chain.xml"))),"ecdsa"),"EC",now));
        reject("external XML entity",()->Updater.parse("<!DOCTYPE AndroidAttestation [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><AndroidAttestation>&x;</AndroidAttestation>".getBytes(StandardCharsets.UTF_8)));
        reject("UTF16 external XML entity",()->Updater.parse("<!DOCTYPE AndroidAttestation [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><AndroidAttestation>&x;</AndroidAttestation>".getBytes(StandardCharsets.UTF_16)));
        JSONObject revoked=new JSONObject().put(chain.get(0).getSerialNumber().toString(16),new JSONObject().put("status","REVOKED"));
        reject("Google revocation hit",()->Updater.validateRevocations(chain,revoked));
        JSONObject alternateSerial=new JSONObject().put("00"+chain.get(0).getSerialNumber().toString(16).toUpperCase(),new JSONObject());
        reject("normalized revocation serial",()->Updater.validateRevocations(chain,alternateSerial));
        JSONObject cfg=new JSONObject().put("teeDir",new File(dir,"tee").getPath()).put("stateDir",new File(dir,"state").getPath())
                .put("downloadDir",new File(dir,"downloads").getPath()).put("renewBeforeDays",3).put("sourceUrl","https://keybox.kowx712.cc/")
                .put("trustedEcRootSha256",Updater.sha256(chain.get(chain.size()-1).getEncoded())).put("revocationUrl",args[1]).put("testMode",true);
        File live=new File(cfg.getString("teeDir"),"keybox.xml");live.getParentFile().mkdirs();Updater.atomic(live,old);
        Updater helper=new Updater(cfg);helper.install(candidate,now);
        Document merged=Updater.parse(Updater.read(live));
        yes(Arrays.equals(Updater.serializeKey(Updater.key(Updater.parse(old),"rsa")),Updater.serializeKey(Updater.key(merged,"rsa"))),"RSA content preserved");
        yes(Arrays.equals(Updater.read(new File(helper.stateDir,"previous-keybox.xml")),old),"exact previous keybox backed up");
        reject("same or shorter expiry",()->helper.install(candidate,now));
        Updater.atomic(live,old);cfg.put("trustedEcRootSha256","bad");
        reject("untrusted root",()->new Updater(cfg).install(candidate,now));
        yes(Arrays.equals(Updater.read(live),old),"rejection leaves active file unchanged");
        cfg.put("trustedEcRootSha256",Updater.sha256(chain.get(chain.size()-1).getEncoded())).put("testRejectActivation",true);
        reject("activation failure",()->new Updater(cfg).install(candidate,now));
        yes(Arrays.equals(Updater.read(live),old),"activation failure rolls back exact bytes");
        JSONObject journal=new JSONObject().put("previousSha256",Updater.sha256(old)).put("newSha256",Updater.sha256(candidate));
        Updater.atomic(new File(helper.stateDir,"previous-keybox.xml"),old);Updater.atomic(live,candidate);
        Updater.atomic(new File(helper.stateDir,"transaction.json"),journal.toString().getBytes(StandardCharsets.UTF_8));helper.recover();
        yes(Arrays.equals(Updater.read(live),old),"interrupted transaction recovers");
        helper.check(now+2*Updater.DAY);
        yes(helper.state.has("lastReminder"),"expiry threshold triggers reminder");
        cfg.put("testRejectActivation",false);
        File inbox=new File(helper.stateDir,"ui-inbox");inbox.mkdirs();
        File upload=new File(inbox,"import.TestUpload123");Updater.atomic(upload,candidate);
        helper.updateDates(now);
        JSONObject uiResult=helper.importSelected(upload,now);
        yes(uiResult.getBoolean("ok"),"selected file imports through the verified transaction");
        yes(Arrays.equals(Updater.serializeKey(Updater.key(Updater.parse(old),"rsa")),Updater.serializeKey(Updater.key(Updater.parse(Updater.read(live)),"rsa"))),"selected import preserves RSA");
        yes(helper.state.getString("lastImportSha256").equals(Updater.sha256(candidate)),"selected import records digest without private content");
        yes(!helper.importSelected(upload,now).getBoolean("ok"),"selected file with unchanged expiry is rejected");
        Updater.atomic(live,old);
        yes(!helper.importSelected(new File(dir,"new.xml"),now).getBoolean("ok"),"selected import cannot read arbitrary paths");
        File link=new File(inbox,"import.TestLink123");Files.deleteIfExists(link.toPath());Files.createSymbolicLink(link.toPath(),upload.toPath());
        yes(!helper.importSelected(link,now).getBoolean("ok"),"selected import rejects symbolic links");
        Updater.atomic(upload,"<invalid/>".getBytes(StandardCharsets.UTF_8));
        yes(!helper.importSelected(upload,now).getBoolean("ok"),"selected invalid XML returns a structured rejection");
        yes(Arrays.equals(Updater.read(live),old),"selected rejection leaves active certificate unchanged");
        Updater.atomic(upload,candidate);cfg.put("revocationUrl",args[1]+"/unavailable");
        JSONObject offline=helper.importSelected(upload,now);
        yes(!offline.getBoolean("ok") && offline.getBoolean("retryable"),"selected import offers retry when Google check is unavailable");
        yes(Arrays.equals(Updater.read(live),old),"offline selected import leaves active certificate unchanged");
        System.out.println("VERIFIED " + count + " checks");
    }
}
