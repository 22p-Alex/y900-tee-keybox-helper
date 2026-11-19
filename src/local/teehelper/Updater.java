package local.teehelper;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.*;

/** One-shot root helper. It never requests a website download or a CAPTCHA token. */
public final class Updater {
    static final int LIMIT = 1024 * 1024;
    static final long DAY = 86400000L;
    static final String TAG = "tee-keybox-helper";
    final JSONObject cfg;
    final File stateDir, teeDir, downloadDir;
    final File stateFile;
    JSONObject state;

    Updater(JSONObject cfg) throws Exception {
        this.cfg = cfg;
        stateDir = new File(cfg.getString("stateDir"));
        teeDir = new File(cfg.getString("teeDir"));
        downloadDir = new File(cfg.getString("downloadDir"));
        stateFile = new File(stateDir, "status.json");
        if (!stateDir.exists() && !stateDir.mkdirs()) throw new IOException("state directory unavailable");
        secure(stateDir, true);
        state = stateFile.isFile() ? new JSONObject(text(read(stateFile))) : new JSONObject();
    }

    public static void main(String[] args) {
        try {
            if (args.length < 2 || args.length > 3) throw new IllegalArgumentException("usage: config.json action [selected-file]");
            boolean interactive = "import-selected".equals(args[1]) || "ui-status".equals(args[1]);
            require(args.length == ("import-selected".equals(args[1]) ? 3 : 2), "参数数量不符");
            Updater u = new Updater(new JSONObject(text(read(new File(args[0])))));
            try (RandomAccessFile lock = new RandomAccessFile(new File(u.stateDir, "operation.lock"), "rw");
                 FileChannel channel = lock.getChannel(); FileLock held = channel.tryLock()) {
                if (held == null) {
                    if (interactive) System.out.println(new JSONObject().put("ok", false).put("message", "正在处理另一个请求，请稍后重试。"));
                    return;
                }
                if ("status".equals(args[1])) { System.out.println(u.state.toString(2)); return; }
                if (interactive) {
                    long now = System.currentTimeMillis();
                    u.recover();
                    u.updateDates(now);
                    JSONObject result = "import-selected".equals(args[1])
                            ? u.importSelected(new File(args[2]), now)
                            : new JSONObject().put("ok", true);
                    u.save();
                    result.put("status", u.state);
                    System.out.println(result);
                    return;
                }
                if ("validate-active".equals(args[1])) {
                    Document active = parse(read(new File(u.teeDir, "keybox.xml")));
                    List<X509Certificate> ec = validateKey(key(active, "ecdsa"), "EC", System.currentTimeMillis());
                    require(sha256(ec.get(ec.size()-1).getEncoded()).equals(u.cfg.getString("trustedEcRootSha256")), "ECDSA根不符");
                    validateKey(key(active, "rsa"), "RSA", System.currentTimeMillis());
                    System.out.println("active ECDSA/RSA signatures and private keys verified");
                    return;
                }
                if ("notify-test".equals(args[1])) {
                    require(u.notifyUser("TEE 证书提醒测试", "到期前会提醒。请在原网站下载新 keybox 到 Download，验证通过后会自动导入。"), "系统通知测试失败");
                    return;
                }
                if (!"check".equals(args[1]) && !"scan".equals(args[1])) throw new IllegalArgumentException("unknown action");
                long now = System.currentTimeMillis();
                if (!u.state.has("installedAt")) u.state.put("installedAt", now);
                u.state.put("lastCheck", now);
                u.recover();
                u.check(now);
                u.scan(now);
                u.save();
                System.out.println(u.state.toString());
            }
        } catch (Exception e) {
            // Do not print response bodies, XML, private keys, or stack traces.
            System.err.println("TEE helper failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            System.exit(1);
        }
    }

    void updateDates(long now) throws Exception {
        Document active = parse(read(new File(teeDir, "keybox.xml")));
        List<X509Certificate> chain = certificates(key(active, "ecdsa"));
        long expiry = nearestExpiry(chain);
        state.put("currentEcExpiry", expiry);
        state.put("currentEcExpiryLocal", date(expiry));
        long threshold = expiry - cfg.getInt("renewBeforeDays") * DAY;
        state.put("remindFrom", threshold);
        state.put("remindFromLocal", date(threshold));
        state.put("mode", "manual-download-auto-verified-import");
        state.put("sourceUrl", cfg.getString("sourceUrl"));
    }

    void check(long now) throws Exception {
        updateDates(now);
        long threshold = state.getLong("remindFrom"), expiry = state.getLong("currentEcExpiry");
        if (now >= threshold && now - state.optLong("lastReminder", 0) >= DAY) {
            if (notifyUser("TEE 证书即将到期", "当前证书到期：" + date(expiry)
                    + "。请打开原网站，下载 keybox.xml 到 Download；验证通过后自动导入。")) state.put("lastReminder", now);
        }
    }

    JSONObject importSelected(File file, long now) throws Exception {
        JSONObject result = new JSONObject().put("ok", false).put("retryable", false);
        try {
            File inbox = new File(stateDir, "ui-inbox").getCanonicalFile();
            require(file.getName().matches("import\\.[A-Za-z0-9]{6,32}")
                    && !Files.isSymbolicLink(file.toPath()) && file.isFile()
                    && file.getCanonicalFile().getParentFile().equals(inbox), "选择文件的暂存路径无效");
            byte[] bytes = read(file);
            install(bytes, now);
            String hash = sha256(bytes);
            state.put("lastImport", now).put("lastImportFile", "模块界面选择的文件").put("lastImportSha256", hash);
            state.remove("lastError");
            JSONArray seen = state.optJSONArray("processedHashes");
            if (seen == null) { seen = new JSONArray(); state.put("processedHashes", seen); }
            if (!contains(seen, hash)) seen.put(hash);
            while (seen.length() > 64) seen.remove(0);
            notifyUser("TEE 新证书已导入", "模块界面选择的证书校验通过，旧证书已备份，RSA 链已保留。到期："
                    + state.getString("currentEcExpiryLocal") + "。建议再运行一次 Play Integrity 检测。");
            result.put("ok", true).put("message", "新证书已导入，旧证书已备份。建议再运行一次 Play Integrity 检测。");
        } catch (Retryable e) {
            result.put("retryable", true).put("message", "Google 联网校验未完成。请打开 FlClash 后再次点击校验并导入。");
        } catch (Exception e) {
            // Parser/crypto exception text may contain file content; only expose our
            // fixed validation messages to the WebUI, never XML or private keys.
            String message = e.getClass() == IOException.class && e.getMessage() != null
                    && e.getMessage().matches("[\\u3400-\\u9fffA-Za-z0-9 ，。；：、/]+")
                    ? e.getMessage() : "文件格式、证书链或私钥校验未通过";
            result.put("message", "未导入：" + message + "。");
        }
        return result;
    }

    void scan(long now) throws Exception {
        File[] files = downloadDir.listFiles();
        if (files == null) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        JSONArray seen = state.optJSONArray("processedHashes");
        if (seen == null) { seen = new JSONArray(); state.put("processedHashes", seen); }
        for (File f : files) {
            if (!f.getName().matches("(?i)keybox[a-z0-9 ._()\\-]*\\.xml") || !f.isFile()
                    || f.lastModified() < state.getLong("installedAt")
                    || Files.isSymbolicLink(f.toPath())
                    || !f.getCanonicalFile().getParentFile().equals(downloadDir.getCanonicalFile())) continue;
            byte[] bytes;
            try { bytes = read(f); } catch (IOException e) { continue; }
            String hash = sha256(bytes);
            if (contains(seen, hash)) continue;
            try {
                install(bytes, now);
                state.put("lastImport", now);
                state.put("lastImportFile", f.getName());
                state.put("lastImportSha256", hash);
                state.remove("lastError");
                notifyUser("TEE 新证书已导入", "证书链、私钥匹配和撤销检查通过，RSA 链已保留。到期："
                        + state.getString("currentEcExpiryLocal") + "。建议再运行一次 Play Integrity 检测。");
                seen.put(hash);
            } catch (Retryable e) {
                state.put("lastError", "联网验证未完成；保留当前证书，下次检查重试。");
                if (!f.getName().equals(state.optString("pendingFile")))
                    notifyUser("TEE 新证书等待联网校验", "请保持 Google 网络可用；撤销检查完成后才能导入，下次检查会自动重试。");
                state.put("pendingFile", f.getName());
                // No processed marker: retry on the next check, without fetching a keybox.
            } catch (Exception e) {
                state.put("lastError", "候选证书拒绝：" + e.getMessage());
                state.put("rejectedAt", now);
                notifyUser("TEE 新证书未导入", "候选证书验证未通过：" + e.getMessage() + "。当前证书已保留。");
                seen.put(hash);
            }
            while (seen.length() > 64) seen.remove(0);
            save();
        }
    }

    void install(byte[] candidateBytes, long now) throws Exception {
        File live = new File(teeDir, "keybox.xml");
        byte[] previous = read(live);
        Document current = parse(previous), candidate = parse(candidateBytes);
        Element newEc = key(candidate, "ecdsa");
        List<X509Certificate> newChain = validateKey(newEc, "EC", now);
        String root = sha256(newChain.get(newChain.size() - 1).getEncoded());
        require(root.equals(cfg.getString("trustedEcRootSha256")), "ECDSA 根证书与已固定的 Google 根不符");
        long oldExpiry = nearestExpiry(certificates(key(current, "ecdsa")));
        long newExpiry = nearestExpiry(newChain);
        require(newExpiry > oldExpiry, "新证书没有延长有效期");
        require(newExpiry > now + cfg.getInt("renewBeforeDays") * DAY, "新证书剩余有效期不足3天");
        Element rsa = key(current, "rsa");
        validateKey(rsa, "RSA", now);
        JSONObject revocations;
        try {
            revocations = new JSONObject(text(http(cfg.getString("revocationUrl"), null)))
                    .getJSONObject("entries");
        } catch (Exception e) { throw new Retryable(); }
        validateRevocations(newChain, revocations);
        // Build a single-Keybox document. The downloaded file contributes only ECDSA.
        Document merged = parse(candidateBytes);
        Element box = (Element) merged.getElementsByTagName("Keybox").item(0);
        NodeList keys = box.getElementsByTagName("Key");
        for (int i = keys.getLength() - 1; i >= 0; i--) {
            Element k = (Element) keys.item(i);
            if (!"ecdsa".equals(k.getAttribute("algorithm"))) box.removeChild(k);
        }
        box.appendChild(merged.importNode(rsa, true));
        byte[] output = serialize(merged);
        // Reparse the serialized data before any write to the active path.
        Document checked = parse(output);
        validateKey(key(checked, "ecdsa"), "EC", now);
        validateKey(key(checked, "rsa"), "RSA", now);
        require(Arrays.equals(previous, read(live)), "当前证书在验证期间发生变化，请重试");
        String oldHash = sha256(previous);
        File backup = new File(stateDir, "previous-keybox.xml");
        atomic(backup, previous);
        // Transaction journal allows a killed updater to recover without guessing.
        JSONObject transaction = new JSONObject().put("previousSha256", oldHash)
                .put("newSha256", sha256(output)).put("startedAt", now);
        atomic(new File(stateDir, "transaction.json"), transaction.toString().getBytes(StandardCharsets.UTF_8));
        atomic(live, output);
        try {
            if (cfg.optBoolean("testMode", false)) {
                if (cfg.optBoolean("testRejectActivation", false)) throw new IOException("activation rejected");
            } else {
                verifyActivation(newChain.get(0).getSerialNumber().toString(16));
            }
            state.put("currentEcExpiry", newExpiry).put("currentEcExpiryLocal", date(newExpiry));
            state.put("remindFrom", newExpiry - cfg.getInt("renewBeforeDays") * DAY);
            state.put("remindFromLocal", date(newExpiry - cfg.getInt("renewBeforeDays") * DAY));
            state.put("backupSha256", oldHash);
            state.remove("pendingFile");
            new File(stateDir, "transaction.json").delete();
        } catch (Exception e) {
            // Do not overwrite a third-party edit while rolling back our own write.
            if (sha256(read(live)).equals(sha256(output))) atomic(live, previous);
            new File(stateDir, "transaction.json").delete();
            throw new IOException("TEE 未确认加载新证书，已回退");
        }
    }

    void verifyActivation(String serial) throws Exception {
        String token = text(read(new File(teeDir, "admin.token"))).trim();
        for (int i = 0; i < 8; i++) {
            Thread.sleep(1000);
            try {
                JSONObject result = new JSONObject(text(http("http://127.0.0.1:8790/keybox/inspect?name=keybox.xml", token)));
                require(result.getBoolean("ok"), "TEE keybox inspect failed");
                JSONArray keys = result.getJSONArray("keys");
                boolean ecOk = false, rsaOk = false;
                for (int j = 0; j < keys.length(); j++) {
                    JSONObject k = keys.getJSONObject(j);
                    if (!"ok".equals(k.optString("linkage"))) continue;
                    if ("rsa".equals(k.optString("algorithm"))) rsaOk = true;
                    if ("ecdsa".equals(k.optString("algorithm"))
                            && serial.equalsIgnoreCase(k.getJSONArray("certs").getJSONObject(0).getString("serial"))) ecOk = true;
                }
                JSONObject status = new JSONObject(text(http("http://127.0.0.1:8790/status", token)));
                if (ecOk && rsaOk && status.optBoolean("ok") && "keymint".equals(status.getJSONObject("lib").optString("hook"))) return;
            } catch (Exception ignored) { }
        }
        throw new IOException("TEE activation unconfirmed");
    }

    void recover() throws Exception {
        File journal = new File(stateDir, "transaction.json");
        if (!journal.isFile()) return;
        JSONObject txn = new JSONObject(text(read(journal)));
        File live = new File(teeDir, "keybox.xml"), backup = new File(stateDir, "previous-keybox.xml");
        if (sha256(read(live)).equals(txn.getString("newSha256"))) {
            byte[] old = read(backup);
            require(sha256(old).equals(txn.getString("previousSha256")), "回退备份校验失败");
            atomic(live, old);
        }
        journal.delete();
    }

    boolean notifyUser(String title, String message) {
        if (cfg.optBoolean("testMode", false)) return true;
        try {
        // This ROM drops ROOT_PKG notifications; use the existing shell package
        // identity and verify an actual NotificationRecord, without permission changes.
        // The ROM's shell PendingIntent path rejects package android, so include
        // the original website as text instead of promising a broken tap action.
        String command = "cmd notification post -v -t " + quote(title) + " -S bigtext "
                + quote(TAG) + " " + quote(message + " 来源：" + cfg.getString("sourceUrl"));
        Process p = new ProcessBuilder("su", "2000", "-c", command).redirectErrorStream(true).start();
        String receipt = text(readStream(p.getInputStream(), LIMIT));
        if (p.waitFor() != 0) throw new IOException("系统通知发送失败");
        require(receipt.contains("posted:"), "系统未确认通知显示");
        state.remove("notificationError");
        return true;
        } catch (Exception e) {
            try { state.put("notificationError", "系统通知发送失败，下一次检查重试。"); } catch (Exception ignored) { }
            return false;
        }
    }

    void save() throws Exception { atomic(stateFile, state.toString(2).getBytes(StandardCharsets.UTF_8)); }
    static String quote(String s) { return "'" + s.replace("'", "'\"'\"'") + "'"; }
    static boolean contains(JSONArray a, String s) { for (int i=0;i<a.length();i++) if (s.equals(a.optString(i))) return true; return false; }
    static String date(long ms) { SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT); f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai")); return f.format(new Date(ms)); }
    static String text(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
    static void require(boolean ok, String reason) throws IOException { if (!ok) throw new IOException(reason); }
    static byte[] read(File f) throws IOException { try (InputStream s=new FileInputStream(f)) { return readStream(s, LIMIT); } }
    static byte[] readStream(InputStream s, int limit) throws IOException {
        ByteArrayOutputStream b=new ByteArrayOutputStream(); byte[] buf=new byte[8192]; int n;
        while ((n=s.read(buf))!=-1) { if (b.size()+n>limit) throw new IOException("输入文件过大"); b.write(buf,0,n); }
        return b.toByteArray();
    }
    static String sha256(byte[] b) throws Exception { byte[] digest=MessageDigest.getInstance("SHA-256").digest(b); StringBuilder s=new StringBuilder(); for(byte v:digest)s.append(String.format(Locale.ROOT,"%02x",v&255)); return s.toString(); }
    static void secure(File f, boolean directory) throws IOException { Files.setPosixFilePermissions(f.toPath(),PosixFilePermissions.fromString(directory?"rwx------":"rw-------")); }
    static void atomic(File f, byte[] bytes) throws Exception {
        File tmp=File.createTempFile(".teehelper-", ".tmp", f.getParentFile());
        try {
            secure(tmp,false);
            try(FileOutputStream out=new FileOutputStream(tmp)){out.write(bytes);out.getFD().sync();}
            Files.move(tmp.toPath(),f.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { tmp.delete(); }
    }
    static byte[] http(String address, String token) throws Exception {
        URL url=new URL(address);
        require("https".equals(url.getProtocol()) || ("http".equals(url.getProtocol()) && "127.0.0.1".equals(url.getHost())), "仅支持HTTPS或本地管理接口");
        HttpURLConnection c=(HttpURLConnection)url.openConnection();
        c.setConnectTimeout(10000);c.setReadTimeout(15000);c.setInstanceFollowRedirects(false);
        if(token!=null)c.setRequestProperty("X-Teesim-Token",token);
        try { require(c.getResponseCode()==200,"联网验证HTTP失败");try(InputStream s=c.getInputStream()){return readStream(s,LIMIT);} }
        finally{c.disconnect();}
    }
    static Document parse(byte[] bytes) throws Exception {
        String s=text(bytes);
        require(s.indexOf('\u0000') < 0 && !s.toUpperCase(Locale.ROOT).contains("<!DOCTYPE") && !s.toUpperCase(Locale.ROOT).contains("<!ENTITY"),"XML外部实体被拒绝");
        DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setExpandEntityReferences(false);f.setNamespaceAware(false);
        Document d=f.newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
        require("AndroidAttestation".equals(d.getDocumentElement().getTagName()),"文件不是AndroidAttestation keybox");
        require(d.getElementsByTagName("Keybox").getLength()==1,"仅允许单个Keybox");
        require(d.getElementsByTagName("NumberOfKeyboxes").getLength()==1 && "1".equals(d.getElementsByTagName("NumberOfKeyboxes").item(0).getTextContent().trim()),"Keybox数量声明不符");
        return d;
    }
    static Element key(Document d, String algorithm) throws Exception {
        NodeList list=d.getElementsByTagName("Key");Element found=null;
        for(int i=0;i<list.getLength();i++){Element k=(Element)list.item(i);if(algorithm.equals(k.getAttribute("algorithm"))){require(found==null,"重复的"+algorithm+"密钥");found=k;}}
        require(found!=null,"缺少"+algorithm+"密钥");return found;
    }
    static byte[] pem(String s) { return Base64.getDecoder().decode(s.replaceAll("-----[^-]+-----","").replaceAll("\\s", "")); }
    static List<X509Certificate> certificates(Element key) throws Exception {
        NodeList certs=key.getElementsByTagName("Certificate");require(certs.getLength()>=2 && certs.getLength()<=8,"证书链长度异常");
        NodeList counts=key.getElementsByTagName("NumberOfCertificates");require(counts.getLength()==1 && Integer.parseInt(counts.item(0).getTextContent().trim())==certs.getLength(),"证书数量声明不符");
        List<X509Certificate> out=new ArrayList<>();CertificateFactory cf=CertificateFactory.getInstance("X.509");
        for(int i=0;i<certs.getLength();i++)out.add((X509Certificate)cf.generateCertificate(new ByteArrayInputStream(pem(certs.item(i).getTextContent()))));
        return out;
    }
    static long nearestExpiry(List<X509Certificate> chain) { long min=Long.MAX_VALUE;for(X509Certificate c:chain)min=Math.min(min,c.getNotAfter().getTime());return min; }
    static List<X509Certificate> validateKey(Element key, String algorithm, long now) throws Exception {
        List<X509Certificate> chain=certificates(key);
        for(int i=0;i<chain.size();i++){
            X509Certificate c=chain.get(i);c.checkValidity(new Date(now));require(c.getBasicConstraints()>=0,"签发证书缺少CA约束");
            boolean[] usage=c.getKeyUsage();require(usage!=null && usage.length>5 && usage[5],"签发证书缺少keyCertSign用途");
            X509Certificate issuer=chain.get(Math.min(i+1,chain.size()-1));
            require(c.getIssuerX500Principal().equals(issuer.getSubjectX500Principal()),"证书链颁发者不匹配");c.verify(issuer.getPublicKey());
        }
        require(algorithm.equals(chain.get(0).getPublicKey().getAlgorithm()),"密钥算法不符");
        NodeList p=key.getElementsByTagName("PrivateKey");require(p.getLength()==1,"私钥数量异常");
        String source=p.item(0).getTextContent();byte[] encoded=pem(source);
        if(source.contains("BEGIN EC PRIVATE KEY"))encoded=der(0x30,join(new byte[]{2,1,0},hex("301306072a8648ce3d020106082a8648ce3d030107"),der(4,encoded)));
        else if(source.contains("BEGIN RSA PRIVATE KEY"))encoded=der(0x30,join(new byte[]{2,1,0},hex("300d06092a864886f70d0101010500"),der(4,encoded)));
        else require(source.contains("BEGIN PRIVATE KEY"),"不支持的私钥格式");
        PrivateKey privateKey=KeyFactory.getInstance(algorithm).generatePrivate(new PKCS8EncodedKeySpec(encoded));
        byte[] challenge=new byte[32];new SecureRandom().nextBytes(challenge);
        Signature sign=Signature.getInstance("EC".equals(algorithm)?"SHA256withECDSA":"SHA256withRSA");sign.initSign(privateKey);sign.update(challenge);byte[] proof=sign.sign();
        sign.initVerify(chain.get(0).getPublicKey());sign.update(challenge);require(sign.verify(proof),"私钥与叶证书不匹配");
        return chain;
    }
    static void validateRevocations(List<X509Certificate> chain, JSONObject entries) throws Exception {
        Set<String> serials = new HashSet<>();
        Iterator<String> names = entries.keys();
        while (names.hasNext()) serials.add(names.next().toLowerCase(Locale.ROOT).replaceFirst("^0+", ""));
        for(X509Certificate c:chain){String serial=c.getSerialNumber().toString(16).replaceFirst("^0+","");require(!serials.contains(serial),"证书已在Google撤销列表中");}
    }
    static byte[] serializeKey(Element e) throws Exception {
        Document d=DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();d.appendChild(d.importNode(e,true));return serialize(d);
    }
    static byte[] serialize(Document d) throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();javax.xml.transform.Transformer t=TransformerFactory.newInstance().newTransformer();
        t.setOutputProperty(OutputKeys.ENCODING,"UTF-8");t.transform(new DOMSource(d),new StreamResult(out));return out.toByteArray();
    }
    static byte[] hex(String s){byte[] out=new byte[s.length()/2];for(int i=0;i<out.length;i++)out[i]=(byte)Integer.parseInt(s.substring(i*2,i*2+2),16);return out;}
    static byte[] join(byte[]...parts)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();for(byte[]p:parts)b.write(p);return b.toByteArray();}
    static byte[] der(int tag,byte[]body)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();b.write(tag);if(body.length<128)b.write(body.length);else{int n=body.length,count=0;while(n>0){count++;n>>=8;}b.write(128|count);for(int i=count-1;i>=0;i--)b.write((body.length>>(8*i))&255);}b.write(body);return b.toByteArray();}
    static final class Retryable extends Exception { }
}
