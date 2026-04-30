package com.roadtrip.china;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.text.TextUtils;

import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import fi.iki.elonen.NanoHTTPD;

@CapacitorPlugin(name = "LanSync")
public class LanSyncPlugin extends Plugin {
    private static final String SERVICE_TYPE = "_roadtrip-sync._tcp.";
    private static final int SOCKET_TIMEOUT_MS = 12000;
    private static final int READ_TIMEOUT_MS = 15000;

    private final Map<String, PeerInfo> peers = new ConcurrentHashMap<>();
    private final Map<String, PendingSyncRequest> pendingRequests = new ConcurrentHashMap<>();

    private NsdManager nsdManager;
    private WifiManager wifiManager;
    private WifiManager.MulticastLock multicastLock;
    private NsdManager.DiscoveryListener discoveryListener;
    private NsdManager.RegistrationListener registrationListener;
    private SyncServer syncServer;
    private String localServiceName;
    private String receiverDeviceName;

    @Override
    public void load() {
        Context context = getContext().getApplicationContext();
        nsdManager = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        wifiManager = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
    }

    @Override
    protected void handleOnDestroy() {
        stopDiscoveryInternal();
        stopReceiverInternal();
        super.handleOnDestroy();
    }

    @PluginMethod
    public void getDeviceInfo(PluginCall call) {
        JSObject result = new JSObject();
        result.put("deviceName", getDefaultDeviceName());
        result.put("platform", "android");
        call.resolve(result);
    }

    @PluginMethod
    public void startReceiver(PluginCall call) {
        if (nsdManager == null) {
            call.reject("NSD service unavailable");
            return;
        }

        stopReceiverInternal();
        acquireMulticastLock();

        receiverDeviceName = call.getString("deviceName", getDefaultDeviceName());
        int port = findOpenPort();
        if (port <= 0) {
            call.reject("No free port for sync receiver");
            return;
        }

        syncServer = new SyncServer(port, this);
        try {
            syncServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
        } catch (IOException ex) {
            syncServer = null;
            call.reject("Failed to start sync receiver", ex);
            return;
        }

        localServiceName = buildServiceName(receiverDeviceName);
        NsdServiceInfo serviceInfo = new NsdServiceInfo();
        serviceInfo.setServiceType(SERVICE_TYPE);
        serviceInfo.setServiceName(localServiceName);
        serviceInfo.setPort(syncServer.getListeningPort());

        registrationListener = new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo nsdServiceInfo) {
                localServiceName = nsdServiceInfo.getServiceName();
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
                emitError("Receiver registration failed: " + errorCode);
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo nsdServiceInfo) {
            }

            @Override
            public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode) {
            }
        };

        try {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, registrationListener);
        } catch (Exception ex) {
            stopReceiverInternal();
            call.reject("Failed to register sync service", ex);
            return;
        }

        JSObject result = new JSObject();
        result.put("serviceName", localServiceName);
        result.put("deviceName", receiverDeviceName);
        result.put("port", syncServer.getListeningPort());
        call.resolve(result);
    }

    @PluginMethod
    public void stopReceiver(PluginCall call) {
        stopReceiverInternal();
        call.resolve();
    }

    @PluginMethod
    public void startDiscovery(PluginCall call) {
        if (nsdManager == null) {
            call.reject("NSD service unavailable");
            return;
        }

        stopDiscoveryInternal();
        acquireMulticastLock();
        peers.clear();
        emitPeersChanged();

        discoveryListener = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                emitError("Discovery failed: " + errorCode);
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {
            }

            @Override
            public void onDiscoveryStarted(String serviceType) {
            }

            @Override
            public void onDiscoveryStopped(String serviceType) {
            }

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (!SERVICE_TYPE.equals(serviceInfo.getServiceType())) return;
                if (serviceInfo.getServiceName().equals(localServiceName)) return;
                resolveService(serviceInfo);
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {
                if (serviceInfo == null) return;
                peers.remove(serviceInfo.getServiceName());
                emitPeersChanged();
            }
        };

        try {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
            call.resolve();
        } catch (Exception ex) {
            call.reject("Failed to start discovery", ex);
        }
    }

    @PluginMethod
    public void stopDiscovery(PluginCall call) {
        stopDiscoveryInternal();
        call.resolve();
    }

    @PluginMethod
    public void listPeers(PluginCall call) {
        JSObject result = new JSObject();
        result.put("peers", buildPeerArray());
        call.resolve(result);
    }

    @PluginMethod
    public void requestSync(PluginCall call) {
        String peerId = call.getString("peerId");
        if (TextUtils.isEmpty(peerId)) {
            call.reject("peerId is required");
            return;
        }
        PeerInfo peer = peers.get(peerId);
        if (peer == null) {
            call.reject("Peer not found");
            return;
        }
        String requesterName = call.getString("requesterName", getDefaultDeviceName());
        String requesterDeviceId = call.getString("requesterDeviceId", "");

        getBridge().execute(() -> {
            String requestId = UUID.randomUUID().toString();
            try {
                JSONObject payload = new JSONObject();
                payload.put("requestId", requestId);
                payload.put("requesterName", requesterName);
                payload.put("requesterDeviceId", requesterDeviceId);
                JSONObject response = postJson(peer, "/sync/request", payload);
                JSObject result = new JSObject();
                result.put("requestId", requestId);
                result.put("status", response.optString("status", "pending"));
                call.resolve(result);
            } catch (Exception ex) {
                call.reject("Failed to request sync", ex);
            }
        });
    }

    @PluginMethod
    public void checkSyncRequestStatus(PluginCall call) {
        String peerId = call.getString("peerId");
        String requestId = call.getString("requestId");
        if (TextUtils.isEmpty(peerId) || TextUtils.isEmpty(requestId)) {
            call.reject("peerId and requestId are required");
            return;
        }
        PeerInfo peer = peers.get(peerId);
        if (peer == null) {
            call.reject("Peer not found");
            return;
        }

        getBridge().execute(() -> {
            try {
                JSONObject response = getJson(peer, "/sync/request-status?id=" + URLEncoder.encode(requestId, "UTF-8"));
                call.resolve(jsObjectFromJson(response));
            } catch (Exception ex) {
                call.reject("Failed to check sync request", ex);
            }
        });
    }

    @PluginMethod
    public void approveSyncRequest(PluginCall call) {
        String requestId = call.getString("requestId");
        String snapshot = call.getString("snapshot", "{}");
        PendingSyncRequest pending = pendingRequests.get(requestId);
        if (pending == null) {
            call.reject("Request not found");
            return;
        }
        pending.status = "approved";
        pending.receiverSnapshot = snapshot;
        pending.receiverName = call.getString("receiverName", receiverDeviceName != null ? receiverDeviceName : getDefaultDeviceName());
        call.resolve();
    }

    @PluginMethod
    public void rejectSyncRequest(PluginCall call) {
        String requestId = call.getString("requestId");
        PendingSyncRequest pending = pendingRequests.get(requestId);
        if (pending == null) {
            call.reject("Request not found");
            return;
        }
        pending.status = "rejected";
        call.resolve();
    }

    @PluginMethod
    public void pushMergedSnapshot(PluginCall call) {
        String peerId = call.getString("peerId");
        String requestId = call.getString("requestId");
        String snapshot = call.getString("snapshot", "{}");
        String senderName = call.getString("senderName", getDefaultDeviceName());
        if (TextUtils.isEmpty(peerId) || TextUtils.isEmpty(requestId)) {
            call.reject("peerId and requestId are required");
            return;
        }
        PeerInfo peer = peers.get(peerId);
        if (peer == null) {
            call.reject("Peer not found");
            return;
        }

        getBridge().execute(() -> {
            try {
                JSONObject payload = new JSONObject();
                payload.put("requestId", requestId);
                payload.put("snapshot", snapshot);
                payload.put("senderName", senderName);
                JSONObject response = postJson(peer, "/sync/complete", payload);
                call.resolve(jsObjectFromJson(response));
            } catch (Exception ex) {
                call.reject("Failed to push merged snapshot", ex);
            }
        });
    }

    synchronized ResponseBundle handleIncomingRequest(JSONObject payload) {
        String requestId = payload.optString("requestId", UUID.randomUUID().toString());
        PendingSyncRequest request = new PendingSyncRequest();
        request.id = requestId;
        request.requesterName = payload.optString("requesterName", "Nearby Device");
        request.requesterDeviceId = payload.optString("requesterDeviceId", "");
        request.status = "pending";
        request.createdAt = System.currentTimeMillis();
        pendingRequests.put(requestId, request);

        JSObject data = new JSObject();
        data.put("requestId", request.id);
        data.put("requesterName", request.requesterName);
        data.put("requesterDeviceId", request.requesterDeviceId);
        emit("syncRequest", data);

        JSONObject response = new JSONObject();
        try {
            response.put("status", "pending");
            response.put("requestId", requestId);
        } catch (JSONException ignored) {
        }
        return new ResponseBundle(202, response);
    }

    synchronized ResponseBundle handleRequestStatus(String requestId) {
        PendingSyncRequest request = pendingRequests.get(requestId);
        JSONObject response = new JSONObject();
        try {
            if (request == null) {
                response.put("status", "missing");
                return new ResponseBundle(404, response);
            }
            response.put("status", request.status);
            if ("approved".equals(request.status)) {
                response.put("snapshot", request.receiverSnapshot != null ? request.receiverSnapshot : "{}");
                response.put("receiverName", request.receiverName != null ? request.receiverName : "");
            }
        } catch (JSONException ignored) {
        }
        return new ResponseBundle(200, response);
    }

    synchronized ResponseBundle handleMergedSnapshot(JSONObject payload) {
        String requestId = payload.optString("requestId", "");
        PendingSyncRequest request = pendingRequests.get(requestId);
        JSONObject response = new JSONObject();
        try {
            if (request == null) {
                response.put("status", "missing");
                return new ResponseBundle(404, response);
            }
            request.status = "completed";
            request.mergedSnapshot = payload.optString("snapshot", "{}");
            request.senderName = payload.optString("senderName", "Nearby Device");

            JSObject data = new JSObject();
            data.put("requestId", requestId);
            data.put("snapshot", request.mergedSnapshot);
            data.put("senderName", request.senderName);
            emit("syncSnapshotReceived", data);

            response.put("status", "applied");
        } catch (JSONException ignored) {
        }
        return new ResponseBundle(200, response);
    }

    private void resolveService(NsdServiceInfo serviceInfo) {
        try {
            nsdManager.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                @Override
                public void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode) {
                }

                @Override
                public void onServiceResolved(NsdServiceInfo resolved) {
                    InetAddress host = resolved.getHost();
                    if (host == null) return;
                    String hostAddress = host.getHostAddress();
                    if (TextUtils.isEmpty(hostAddress)) return;
                    PeerInfo peer = new PeerInfo();
                    peer.id = resolved.getServiceName();
                    peer.serviceName = resolved.getServiceName();
                    peer.host = hostAddress;
                    peer.port = resolved.getPort();
                    peer.lastSeen = System.currentTimeMillis();
                    peers.put(peer.id, peer);
                    emitPeersChanged();
                }
            });
        } catch (Exception ignored) {
        }
    }

    private void stopReceiverInternal() {
        if (nsdManager != null && registrationListener != null) {
            try {
                nsdManager.unregisterService(registrationListener);
            } catch (Exception ignored) {
            }
        }
        registrationListener = null;
        localServiceName = null;
        if (syncServer != null) {
            syncServer.stop();
            syncServer = null;
        }
        pendingRequests.clear();
        releaseMulticastLockIfIdle();
    }

    private void stopDiscoveryInternal() {
        if (nsdManager != null && discoveryListener != null) {
            try {
                nsdManager.stopServiceDiscovery(discoveryListener);
            } catch (Exception ignored) {
            }
        }
        discoveryListener = null;
        peers.clear();
        emitPeersChanged();
        releaseMulticastLockIfIdle();
    }

    private void acquireMulticastLock() {
        if (wifiManager == null) return;
        if (multicastLock == null) {
            multicastLock = wifiManager.createMulticastLock("roadtrip-sync-lock");
            multicastLock.setReferenceCounted(true);
        }
        if (!multicastLock.isHeld()) multicastLock.acquire();
    }

    private void releaseMulticastLockIfIdle() {
        if (multicastLock != null && multicastLock.isHeld() && discoveryListener == null && registrationListener == null) {
            multicastLock.release();
        }
    }

    private String getDefaultDeviceName() {
        String manufacturer = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER.trim();
        String model = Build.MODEL == null ? "Android" : Build.MODEL.trim();
        if (model.toLowerCase(Locale.ROOT).startsWith(manufacturer.toLowerCase(Locale.ROOT))) {
            return capitalize(model);
        }
        return capitalize((manufacturer + " " + model).trim());
    }

    private String capitalize(String value) {
        if (TextUtils.isEmpty(value)) return "Android";
        return value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1);
    }

    private String buildServiceName(String deviceName) {
        String suffix = UUID.randomUUID().toString().substring(0, 4).toUpperCase(Locale.ROOT);
        String sanitized = deviceName == null ? "android" : deviceName.replaceAll("[^a-zA-Z0-9\\-]", "-");
        sanitized = sanitized.replaceAll("-{2,}", "-");
        sanitized = sanitized.length() > 24 ? sanitized.substring(0, 24) : sanitized;
        return "roadtrip-" + sanitized + "-" + suffix;
    }

    private int findOpenPort() {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(0));
            return socket.getLocalPort();
        } catch (IOException ex) {
            return -1;
        }
    }

    private void emitPeersChanged() {
        JSObject data = new JSObject();
        data.put("peers", buildPeerArray());
        emit("peersChanged", data);
    }

    private JSArray buildPeerArray() {
        List<PeerInfo> list = new ArrayList<>(peers.values());
        Collections.sort(list, Comparator.comparingLong((PeerInfo peer) -> peer.lastSeen).reversed());
        JSArray peersArray = new JSArray();
        for (PeerInfo peer : list) {
            JSObject item = new JSObject();
            item.put("id", peer.id);
            item.put("serviceName", peer.serviceName);
            item.put("deviceName", peer.serviceName);
            item.put("host", peer.host);
            item.put("port", peer.port);
            item.put("lastSeen", peer.lastSeen);
            peersArray.put(item);
        }
        return peersArray;
    }

    private void emit(String eventName, JSObject data) {
        if (getActivity() != null) {
            getActivity().runOnUiThread(() -> notifyListeners(eventName, data));
        } else {
            notifyListeners(eventName, data);
        }
    }

    private void emitError(String message) {
        JSObject data = new JSObject();
        data.put("message", message);
        emit("syncError", data);
    }

    private JSONObject postJson(PeerInfo peer, String path, JSONObject payload) throws Exception {
        return requestJson("POST", peer, path, payload.toString());
    }

    private JSONObject getJson(PeerInfo peer, String path) throws Exception {
        return requestJson("GET", peer, path, null);
    }

    private JSONObject requestJson(String method, PeerInfo peer, String path, String body) throws Exception {
        HttpURLConnection connection = null;
        try {
            URL url = new URL("http://" + peer.host + ":" + peer.port + path);
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(SOCKET_TIMEOUT_MS);
            connection.setReadTimeout(READ_TIMEOUT_MS);
            connection.setRequestMethod(method);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            connection.setDoInput(true);
            if (body != null) {
                connection.setDoOutput(true);
                byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
                try (OutputStream outputStream = connection.getOutputStream()) {
                    outputStream.write(bodyBytes);
                }
            }
            int code = connection.getResponseCode();
            InputStream inputStream = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = readAll(inputStream);
            if (TextUtils.isEmpty(text)) return new JSONObject();
            JSONObject json = new JSONObject(text);
            json.put("_statusCode", code);
            return json;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private String readAll(InputStream inputStream) throws IOException {
        if (inputStream == null) return "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            StringBuilder builder = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                builder.append(line);
            }
            return builder.toString();
        }
    }

    private JSObject jsObjectFromJson(JSONObject json) {
        JSObject result = new JSObject();
        if (json == null) return result;
        if (json.names() == null) return result;
        for (int i = 0; i < json.names().length(); i++) {
            String key = json.names().optString(i, null);
            if (key == null) continue;
            result.put(key, json.opt(key));
        }
        return result;
    }

    private static class PeerInfo {
        String id;
        String serviceName;
        String host;
        int port;
        long lastSeen;
    }

    private static class PendingSyncRequest {
        String id;
        String requesterName;
        String requesterDeviceId;
        String receiverName;
        String senderName;
        String status;
        String receiverSnapshot;
        String mergedSnapshot;
        long createdAt;
    }

    private static class ResponseBundle {
        final int statusCode;
        final JSONObject payload;

        ResponseBundle(int statusCode, JSONObject payload) {
            this.statusCode = statusCode;
            this.payload = payload;
        }
    }

    private static class SyncServer extends NanoHTTPD {
        private final LanSyncPlugin plugin;

        SyncServer(int port, LanSyncPlugin plugin) {
            super(port);
            this.plugin = plugin;
        }

        @Override
        public Response serve(IHTTPSession session) {
            String uri = session.getUri();
            try {
                if (Method.POST.equals(session.getMethod()) && "/sync/request".equals(uri)) {
                    JSONObject payload = readJsonBody(session);
                    ResponseBundle bundle = plugin.handleIncomingRequest(payload);
                    return jsonResponse(bundle.statusCode, bundle.payload);
                }
                if (Method.GET.equals(session.getMethod()) && "/sync/request-status".equals(uri)) {
                    String requestId = session.getParms().get("id");
                    ResponseBundle bundle = plugin.handleRequestStatus(requestId);
                    return jsonResponse(bundle.statusCode, bundle.payload);
                }
                if (Method.POST.equals(session.getMethod()) && "/sync/complete".equals(uri)) {
                    JSONObject payload = readJsonBody(session);
                    ResponseBundle bundle = plugin.handleMergedSnapshot(payload);
                    return jsonResponse(bundle.statusCode, bundle.payload);
                }
            } catch (Exception ex) {
                JSONObject error = new JSONObject();
                try {
                    error.put("status", "error");
                    error.put("message", ex.getMessage());
                } catch (JSONException ignored) {
                }
                return jsonResponse(500, error);
            }
            JSONObject notFound = new JSONObject();
            try {
                notFound.put("status", "missing");
            } catch (JSONException ignored) {
            }
            return jsonResponse(404, notFound);
        }

        private JSONObject readJsonBody(IHTTPSession session) throws Exception {
            Map<String, String> files = new ConcurrentHashMap<>();
            session.parseBody(files);
            String body = files.get("postData");
            if (TextUtils.isEmpty(body)) return new JSONObject();
            return new JSONObject(body);
        }

        private Response jsonResponse(int statusCode, JSONObject payload) {
            Response.Status status = Response.Status.lookup(statusCode);
            if (status == null) status = Response.Status.OK;
            Response response = NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", payload.toString());
            response.addHeader("Access-Control-Allow-Origin", "*");
            response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            response.addHeader("Access-Control-Allow-Headers", "Content-Type");
            return response;
        }
    }
}
