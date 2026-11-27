package com.player2.playerengine.player2api.utils;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import org.jetbrains.annotations.Nullable;

public class HTTPUtils {
   // AMCP fork：Player2 云端 AI 总闸。整个 fork 只有这里和 AudioUtils 会联网，
   // 默认全关；需要调试 Player2 时用 -Dplayerengine.player2.network=true 打开。
   public static final boolean PLAYER2_NETWORK = Boolean.getBoolean("playerengine.player2.network");

   static void requireNetwork(String target) throws java.io.IOException {
      if (!PLAYER2_NETWORK) {
         throw new java.io.IOException("AMCP: Player2 network disabled (" + target + ")");
      }
   }

   private static final int DEFAULT_CONNECT_TIMEOUT_MS = 30000;
   static final int DEFAULT_READ_TIMEOUT_MS = 120000;
   public static final int INGESTION_READ_TIMEOUT_MS = 600000;

   public static Map<String, JsonElement> sendRequest(
      String baseUrl, String endpoint, boolean postRequest, JsonObject requestBody, @Nullable Map<String, String> extraHeaders
   ) throws Exception {
      return sendRequest(baseUrl, endpoint, postRequest ? "POST" : "GET", requestBody, extraHeaders);
   }

   public static JsonElement sendRequestElement(
      String baseUrl, String endpoint, String method, JsonObject requestBody, @Nullable Map<String, String> extraHeaders
   ) throws Exception {
      return sendRequestElement(baseUrl, endpoint, method, requestBody, extraHeaders, 120000);
   }

   public static JsonElement sendRequestElement(
      String baseUrl, String endpoint, String method, JsonObject requestBody, @Nullable Map<String, String> extraHeaders, int readTimeoutMs
   ) throws Exception {
      requireNetwork(baseUrl + endpoint);
      URL url = new URI(baseUrl + endpoint).toURL();
      HttpURLConnection connection = (HttpURLConnection)url.openConnection();
      connection.setConnectTimeout(30000);
      connection.setReadTimeout(readTimeoutMs);
      connection.setRequestMethod(method);
      connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
      connection.setRequestProperty("Accept", "application/json; charset=utf-8");
      if (extraHeaders != null) {
         for (Entry<String, String> entry : extraHeaders.entrySet()) {
            connection.setRequestProperty(entry.getKey(), entry.getValue());
         }
      }

      if ((method.equals("POST") || method.equals("PUT")) && requestBody != null) {
         connection.setDoOutput(true);

         try (OutputStream os = connection.getOutputStream()) {
            byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
            os.write(input, 0, input.length);
         } catch (Throwable var14) {
         }
      }

      int responseCode = connection.getResponseCode();
      if (responseCode >= 400) {
         BufferedReader errorReader = new BufferedReader(new InputStreamReader(connection.getErrorStream(), StandardCharsets.UTF_8));
         StringBuilder errorResponse = new StringBuilder();

         String line;
         while ((line = errorReader.readLine()) != null) {
            errorResponse.append(line);
         }

         errorReader.close();
         throw new HttpApiException("HTTP " + responseCode + ": " + connection.getResponseMessage() + " Body: " + errorResponse, responseCode);
      } else {
         BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
         StringBuilder response = new StringBuilder();

         String line;
         while ((line = reader.readLine()) != null) {
            response.append(line);
         }

         reader.close();
         return JsonParser.parseString(response.toString());
      }
   }

   public static Map<String, JsonElement> sendRequest(
      String baseUrl, String endpoint, String method, JsonObject requestBody, @Nullable Map<String, String> extraHeaders
   ) throws Exception {
      return sendRequest(baseUrl, endpoint, method, requestBody, extraHeaders, 120000);
   }

   public static Map<String, JsonElement> sendRequest(
      String baseUrl, String endpoint, String method, JsonObject requestBody, @Nullable Map<String, String> extraHeaders, int readTimeoutMs
   ) throws Exception {
      requireNetwork(baseUrl + endpoint);
      URL url = new URI(baseUrl + endpoint).toURL();
      HttpURLConnection connection = (HttpURLConnection)url.openConnection();
      connection.setConnectTimeout(30000);
      connection.setReadTimeout(readTimeoutMs);
      connection.setRequestMethod(method);
      connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
      connection.setRequestProperty("Accept", "application/json; charset=utf-8");
      if (extraHeaders != null) {
         for (Entry<String, String> entry : extraHeaders.entrySet()) {
            connection.setRequestProperty(entry.getKey(), entry.getValue());
         }
      }

      if ((method.equals("POST") || method.equals("PUT")) && requestBody != null) {
         connection.setDoOutput(true);

         try (OutputStream os = connection.getOutputStream()) {
            byte[] input = requestBody.toString().getBytes(StandardCharsets.UTF_8);
            os.write(input, 0, input.length);
         } catch (Throwable var14) {
         }
      }

      JsonObject jsonResponse = getJsonObject(connection);
      Map<String, JsonElement> responseMap = new HashMap<>();

      for (Entry<String, JsonElement> entry : jsonResponse.entrySet()) {
         responseMap.put(entry.getKey(), entry.getValue());
      }

      return responseMap;
   }

   private static JsonObject getJsonObject(HttpURLConnection connection) throws IOException {
      int responseCode = connection.getResponseCode();
      if (responseCode >= 400) {
         BufferedReader errorReader = new BufferedReader(new InputStreamReader(connection.getErrorStream(), StandardCharsets.UTF_8));
         StringBuilder errorResponse = new StringBuilder();

         String line;
         while ((line = errorReader.readLine()) != null) {
            errorResponse.append(line);
         }

         errorReader.close();
         throw new HttpApiException("HTTP " + responseCode + ": " + connection.getResponseMessage() + " Body: " + errorResponse, responseCode);
      } else if (responseCode != 200) {
         throw new IOException("HTTP " + responseCode + ": " + connection.getResponseMessage());
      } else {
         BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
         StringBuilder response = new StringBuilder();

         String line;
         while ((line = reader.readLine()) != null) {
            response.append(line);
         }

         reader.close();
         String body = response.toString().trim();
         if (body.isEmpty()) {
            return new JsonObject();
         } else {
            JsonElement parsed = JsonParser.parseString(body);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : new JsonObject();
         }
      }
   }
}
