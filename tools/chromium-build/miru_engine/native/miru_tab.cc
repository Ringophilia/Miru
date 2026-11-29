// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

#include "miru_engine/native/miru_tab.h"

#include <algorithm>
#include <string_view>
#include <utility>
#include <vector>

#include "base/android/jni_android.h"
#include "base/android/jni_array.h"
#include "base/android/jni_string.h"
#include "base/android/scoped_java_ref.h"
#include "base/containers/flat_map.h"
#include "base/containers/span.h"
#include "base/functional/bind.h"
#include "base/functional/callback_helpers.h"
#include "base/json/json_writer.h"
#include "base/memory/ref_counted.h"
#include "base/no_destructor.h"
#include "base/rand_util.h"
#include "base/strings/string_number_conversions.h"
#include "base/strings/string_util.h"
#include "base/strings/utf_string_conversions.h"
#include "base/time/time.h"
#include "base/values.h"
#include "components/viz/common/frame_sinks/copy_output_result.h"
#include "content/public/browser/browser_thread.h"
#include "content/public/browser/color_chooser.h"
#include "content/public/browser/context_menu_params.h"
#include "content/public/browser/navigation_controller.h"
#include "content/public/browser/navigation_entry.h"
#include "content/public/browser/navigation_handle.h"
#include "content/public/browser/render_frame_host.h"
#include "content/public/browser/render_widget_host_view.h"
#include "content/public/browser/ssl_status.h"
#include "content/public/browser/web_contents.h"
#include "content/public/common/isolated_world_ids.h"
#include "content/public/common/stop_find_action.h"
#include "miru_core.h"
#include "miru_engine/miru_engine_jni/MiruChromiumTab_jni.h"
#include "miru_engine/native/miru_browser_context.h"
#include "miru_engine/native/miru_client_cert_bridge.h"
#include "miru_engine/native/miru_content_browser_client.h"
#include "miru_engine/native/miru_file_chooser.h"
#include "miru_engine/native/miru_form_popups.h"
#include "miru_engine/native/miru_js_dialog_manager.h"
#include "miru_engine/native/miru_login_delegate.h"
#include "miru_engine/native/miru_media_access_handler.h"
#include "miru_engine/native/miru_tab_helpers.h"
#include "net/cert/cert_status_flags.h"
#include "net/cert/x509_certificate.h"
#include "net/cert/x509_util.h"
#include "services/network/public/mojom/referrer_policy.mojom.h"
#include "third_party/blink/public/mojom/context_menu/context_menu.mojom.h"
#include "third_party/blink/public/mojom/frame/find_in_page.mojom.h"
#include "third_party/jni_zero/jni_zero.h"
#include "ui/gfx/android/java_bitmap.h"
#include "ui/gfx/geometry/rect.h"
#include "ui/gfx/geometry/size.h"

namespace miru {

namespace {

constexpr std::u16string_view kBridgePrefix = u"__MIRU_EVT__:";

base::flat_map<const content::WebContents*, MiruTab*>& TabRegistry() {
  static base::NoDestructor<base::flat_map<const content::WebContents*, MiruTab*>>
      registry;
  return *registry;
}

base::flat_map<int64_t, std::unique_ptr<content::WebContents>>&
PendingAdoptions() {
  static base::NoDestructor<
      base::flat_map<int64_t, std::unique_ptr<content::WebContents>>>
      map;
  return *map;
}

int64_t& NextAdoptId() {
  static int64_t next = 1;
  return next;
}

}  // namespace

// static
MiruTab* MiruTab::FromWebContents(content::WebContents* web_contents) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  auto it = TabRegistry().find(web_contents);
  return it != TabRegistry().end() ? it->second : nullptr;
}

MiruTab::MiruTab(const base::android::JavaRef<jobject>& java_tab,
                 bool off_the_record)
    : java_tab_(java_tab),
      bridge_nonce_(base::HexEncodeLower(base::RandBytesAsVector(16))) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  auto* client = MiruContentBrowserClient::Get();
  CHECK(client);
  MiruBrowserContext* context = off_the_record
                                    ? client->GetOrCreateOffTheRecordContext()
                                    : client->normal_context();
  CHECK(context);
  content::WebContents::CreateParams params(context);
  web_contents_ = content::WebContents::Create(params);
  AttachWebContents();
}

MiruTab::MiruTab(const base::android::JavaRef<jobject>& java_tab,
                 std::unique_ptr<content::WebContents> adopted_contents)
    : java_tab_(java_tab),
      web_contents_(std::move(adopted_contents)),
      bridge_nonce_(base::HexEncodeLower(base::RandBytesAsVector(16))) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  CHECK(web_contents_);
  AttachWebContents();
}

void MiruTab::AttachWebContents() {
  js_dialog_manager_ = std::make_unique<MiruJavaScriptDialogManager>(this);
  web_contents_->SetDelegate(this);
  Observe(web_contents_.get());
  TabRegistry()[web_contents_.get()] = this;

  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_initWebContents(env, java_tab_,
                                       web_contents_->GetJavaWebContents());
}

MiruTab::~MiruTab() {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  MiruMediaAccessHandler::CancelForTab(this);
  MiruFileChooser::CancelForTab(this);
  MiruFormPopups::CancelForTab(this);
  MiruClientCertBridge::CancelForTab(this);
  if (web_contents_) {
    TabRegistry().erase(web_contents_.get());
    Observe(nullptr);
    web_contents_->SetDelegate(nullptr);
    web_contents_.reset();
  }
  js_dialog_manager_.reset();
}

void MiruTab::NotifyAdBlocked(const std::string& blocked_url) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeAdBlocked(
      env, java_tab_,
      base::android::ConvertUTF8ToJavaString(env, blocked_url));
}

void MiruTab::NotifyMediaDetected(const std::string& media_url,
                                  const std::string& kind,
                                  const std::string& mime_type,
                                  int64_t content_length,
                                  const std::string& headers_json) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeMediaDetected(
      env, java_tab_,
      base::android::ConvertUTF8ToJavaString(env, media_url),
      base::android::ConvertUTF8ToJavaString(env, kind),
      base::android::ConvertUTF8ToJavaString(env, mime_type),
      static_cast<jlong>(content_length),
      base::android::ConvertUTF8ToJavaString(env, headers_json));
}

void MiruTab::NotifyIsolatedJsResult(jlong request_id,
                                     const std::string& result_json) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeIsolatedJsResult(
      env, java_tab_, request_id,
      base::android::ConvertUTF8ToJavaString(env, result_json));
}

void MiruTab::FindAll(JNIEnv* env,
                      const jni_zero::JavaRef<jstring>& jquery,
                      bool forward) {
  FindAll(base::android::ConvertJavaStringToUTF16(env, jquery), forward);
}

void MiruTab::FindAll(const std::u16string& query, bool forward) {
  if (!web_contents_ || query.empty()) {
    return;
  }
  auto options = blink::mojom::FindOptions::New();
  options->forward = forward;
  options->new_session = (last_find_query_ != query);
  last_find_query_ = query;
  web_contents_->Find(query, std::move(options), false,
                      [](int /*request_id*/) {});
}

void MiruTab::ClearFind() {
  last_find_query_.clear();
  if (web_contents_) {
    web_contents_->StopFinding(content::STOP_FIND_ACTION_CLEAR_SELECTION);
  }
}

void MiruTab::EvaluateIsolatedJs(JNIEnv* env,
                                 const jni_zero::JavaRef<jstring>& jscript,
                                 bool all_frames,
                                 jlong request_id) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  std::string script = base::android::ConvertJavaStringToUTF8(env, jscript);
  EvaluateIsolatedJsInWebContents(
      web_contents_.get(), bridge_nonce_, std::move(script), all_frames,
      static_cast<int64_t>(request_id),
      base::BindRepeating(
          [](base::WeakPtr<MiruTab> weak_tab, int64_t id,
             const std::string& json) {
            if (weak_tab) {
              weak_tab->NotifyIsolatedJsResult(static_cast<jlong>(id), json);
            }
          },
          AsWeakPtr()));
}

void MiruTab::CaptureThumbnail(JNIEnv*, jint max_width, jlong request_id) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  CaptureWebContentsThumbnail(
      web_contents_.get(), static_cast<int>(max_width),
      static_cast<int64_t>(request_id),
      base::BindOnce(
          [](base::WeakPtr<MiruTab> weak_tab, int64_t id,
             const SkBitmap* bitmap) {
            if (!weak_tab) {
              return;
            }
            JNIEnv* cb_env = base::android::AttachCurrentThread();
            if (!bitmap || bitmap->drawsNothing()) {
              Java_MiruChromiumTab_onNativeThumbnailResult(
                  cb_env, weak_tab->java_tab_, static_cast<jlong>(id), nullptr);
              return;
            }
            auto jbmp = gfx::ConvertToJavaBitmap(
                *bitmap, gfx::OomBehavior::kReturnNullOnOom);
            Java_MiruChromiumTab_onNativeThumbnailResult(
                cb_env, weak_tab->java_tab_, static_cast<jlong>(id), jbmp);
          },
          AsWeakPtr()));
}

void MiruTab::RestoreHistory(JNIEnv* env,
                             const jni_zero::JavaRef<jobjectArray>& jurls,
                             const jni_zero::JavaRef<jobjectArray>& jtitles,
                             jint current_index) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  std::vector<std::string> urls;
  std::vector<std::string> titles;
  if (!jurls.is_null()) {
    base::android::AppendJavaStringArrayToStringVector(env, jurls, &urls);
  }
  if (!jtitles.is_null()) {
    base::android::AppendJavaStringArrayToStringVector(env, jtitles, &titles);
  }
  RestoreTabNavigationHistory(web_contents_.get(), urls, titles,
                              static_cast<int>(current_index));
}

void MiruTab::DestroyTab(JNIEnv*) {
  delete this;
}

void MiruTab::OnJavaScriptDialog(int64_t dialog_id,
                                 int dialog_type,
                                 const std::string& origin,
                                 const std::string& message,
                                 const std::string& default_prompt) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeJavaScriptDialog(
      env, java_tab_, static_cast<jlong>(dialog_id),
      static_cast<jint>(dialog_type),
      base::android::ConvertUTF8ToJavaString(env, origin),
      base::android::ConvertUTF8ToJavaString(env, message),
      base::android::ConvertUTF8ToJavaString(env, default_prompt));
}

void MiruTab::OnBeforeUnloadDialog(int64_t dialog_id,
                                   const std::string& origin,
                                   bool is_reload) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeBeforeUnloadDialog(
      env, java_tab_, static_cast<jlong>(dialog_id),
      base::android::ConvertUTF8ToJavaString(env, origin),
      is_reload ? JNI_TRUE : JNI_FALSE);
}

void MiruTab::OnDialogsCancelled(int64_t dialog_id, bool reset_state) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeDialogsCancelled(
      env, java_tab_, static_cast<jlong>(dialog_id),
      reset_state ? JNI_TRUE : JNI_FALSE);
}

void MiruTab::OnHttpAuthRequest(int64_t auth_id,
                                const std::string& url,
                                const std::string& challenger,
                                const std::string& realm,
                                const std::string& scheme,
                                bool is_proxy,
                                bool previous_failed) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeHttpAuthRequest(
      env, java_tab_, static_cast<jlong>(auth_id),
      base::android::ConvertUTF8ToJavaString(env, url),
      base::android::ConvertUTF8ToJavaString(env, challenger),
      base::android::ConvertUTF8ToJavaString(env, realm),
      base::android::ConvertUTF8ToJavaString(env, scheme),
      is_proxy ? JNI_TRUE : JNI_FALSE,
      previous_failed ? JNI_TRUE : JNI_FALSE);
}

void MiruTab::OnHttpAuthCancelled(int64_t auth_id) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeHttpAuthCancelled(
      env, java_tab_, static_cast<jlong>(auth_id));
}

bool MiruTab::CheckPopupAllowed(const std::string& opener_url,
                                const std::string& target_url,
                                bool user_gesture,
                                bool opener_suppressed) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  jboolean allowed = Java_MiruChromiumTab_onNativeCheckPopupAllowed(
      env, java_tab_,
      base::android::ConvertUTF8ToJavaString(env, opener_url),
      base::android::ConvertUTF8ToJavaString(env, target_url),
      user_gesture ? JNI_TRUE : JNI_FALSE,
      opener_suppressed ? JNI_TRUE : JNI_FALSE);
  return allowed != JNI_FALSE;
}

void MiruTab::OnExternalProtocol(const std::string& url, bool has_user_gesture) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeExternalProtocol(
      env, java_tab_, base::android::ConvertUTF8ToJavaString(env, url),
      has_user_gesture ? JNI_TRUE : JNI_FALSE);
}

void MiruTab::OnFileChooserRequest(int64_t request_id,
                                   int mode,
                                   const std::vector<std::string>& accept_types,
                                   int capture_mode) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeFileChooserRequest(
      env, java_tab_, static_cast<jlong>(request_id), static_cast<jint>(mode),
      base::android::ToJavaArrayOfStrings(env, accept_types),
      static_cast<jint>(capture_mode));
}

void MiruTab::OnDateTimePrompt(int64_t request_id,
                               int type,
                               const std::string& raw_value,
                               const std::string& raw_min,
                               const std::string& raw_max,
                               const std::string& raw_step) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeDateTimePrompt(
      env, java_tab_, static_cast<jlong>(request_id), static_cast<jint>(type),
      base::android::ConvertUTF8ToJavaString(env, raw_value),
      base::android::ConvertUTF8ToJavaString(env, raw_min),
      base::android::ConvertUTF8ToJavaString(env, raw_max),
      base::android::ConvertUTF8ToJavaString(env, raw_step));
}

void MiruTab::OnDateTimePromptClosed(int64_t request_id) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeDateTimePromptClosed(
      env, java_tab_, static_cast<jlong>(request_id));
}

void MiruTab::OnColorPrompt(int64_t request_id,
                            const std::string& initial_color) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeColorPrompt(
      env, java_tab_, static_cast<jlong>(request_id),
      base::android::ConvertUTF8ToJavaString(env, initial_color));
}

void MiruTab::OnColorPromptClosed(int64_t request_id) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeColorPromptClosed(
      env, java_tab_, static_cast<jlong>(request_id));
}

void MiruTab::ResolveJsDialog(JNIEnv* env,
                              jlong dialog_id,
                              jboolean accept,
                              const jni_zero::JavaRef<jstring>& jinput) {
  if (!js_dialog_manager_) {
    return;
  }
  const std::u16string input =
      jinput.is_null() ? std::u16string()
                       : base::android::ConvertJavaStringToUTF16(env, jinput);
  js_dialog_manager_->ResolveDialog(static_cast<int64_t>(dialog_id),
                                    accept != JNI_FALSE, input);
}

void MiruTab::ResolveRepostDialog(JNIEnv*, jboolean resubmit) {
  if (!web_contents_) {
    return;
  }
  if (resubmit != JNI_FALSE) {
    web_contents_->GetController().ContinuePendingReload();
  } else {
    web_contents_->GetController().CancelPendingReload();
  }
}

void MiruTab::NotifyContextMenuClosed(JNIEnv*) {
  if (web_contents_) {
    web_contents_->NotifyContextMenuClosed(GURL());
  }
}

void MiruTab::ReadyToCommitNavigation(
    content::NavigationHandle* navigation_handle) {
  if (navigation_handle && navigation_handle->IsInPrimaryMainFrame() &&
      web_contents_) {
    web_contents_->NotifyPreferencesChanged();
  }
}

void MiruTab::DidFinishNavigation(
    content::NavigationHandle* navigation_handle) {
  if (!navigation_handle->HasCommitted() ||
      navigation_handle->IsErrorPage()) {
    return;
  }
  const GURL& url = navigation_handle->GetURL();
  if (navigation_handle->IsInPrimaryMainFrame()) {
    JNIEnv* env = base::android::AttachCurrentThread();
    Java_MiruChromiumTab_onNativeMainFrameNavigationCommitted(
        env, java_tab_, base::android::ConvertUTF8ToJavaString(env, url.spec()),
        navigation_handle->IsSameDocument() ? JNI_TRUE : JNI_FALSE);
    NotifySecurityState();
  }
  if (!url.SchemeIsHTTPOrHTTPS()) {
    return;
  }
  if (auto* rfh = navigation_handle->GetRenderFrameHost()) {
    InjectCosmeticRulesInFrame(rfh, url.spec());
  }
}

void MiruTab::DidChangeVisibleSecurityState() {
  NotifySecurityState();
}

void MiruTab::NotifySecurityState() {
  if (!web_contents_) {
    return;
  }
  content::NavigationEntry* entry =
      web_contents_->GetController().GetVisibleEntry();
  const GURL url = entry ? entry->GetURL() : GURL();
  const content::SSLStatus* ssl = entry ? &entry->GetSSL() : nullptr;
  const bool is_secure = url.SchemeIsCryptographic() && ssl &&
                         ssl->certificate &&
                         !net::IsCertStatusError(ssl->cert_status);
  JNIEnv* env = base::android::AttachCurrentThread();
  base::android::ScopedJavaLocalRef<jbyteArray> jcert;
  if (ssl && ssl->certificate) {
    std::string_view der =
        net::x509_util::CryptoBufferAsStringPiece(ssl->certificate->cert_buffer());
    if (!der.empty()) {
      jcert = base::android::ToJavaByteArray(env, base::as_byte_span(der));
    }
  }
  Java_MiruChromiumTab_onNativeSecurityStateChanged(
      env, java_tab_, is_secure ? JNI_TRUE : JNI_FALSE, jcert);
}

void MiruTab::DOMContentLoaded(content::RenderFrameHost* render_frame_host) {
  if (!render_frame_host || !render_frame_host->IsRenderFrameLive()) {
    return;
  }
  const GURL& url = render_frame_host->GetLastCommittedURL();
  if (!url.SchemeIsHTTPOrHTTPS()) {
    return;
  }
  InjectCosmeticRulesInFrame(render_frame_host, url.spec());
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeFrameDomReady(
      env, java_tab_,
      render_frame_host->IsInPrimaryMainFrame() ? JNI_TRUE : JNI_FALSE,
      base::android::ConvertUTF8ToJavaString(env, url.spec()));
}

bool MiruTab::DidAddMessageToConsole(
    content::WebContents* /*source*/,
    blink::mojom::ConsoleMessageLevel /*log_level*/,
    const std::u16string& message,
    int32_t /*line_no*/,
    const std::u16string& /*source_id*/) {
  const std::u16string expected =
      std::u16string(kBridgePrefix) + base::UTF8ToUTF16(bridge_nonce_) + u":";
  if (!message.starts_with(expected)) {
    return false;
  }
  const std::string payload =
      base::UTF16ToUTF8(std::u16string_view(message).substr(expected.size()));
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeBridgeEvent(
      env, java_tab_, base::android::ConvertUTF8ToJavaString(env, payload));
  return true;
}

content::WebContents* MiruTab::OpenURLFromTab(
    content::WebContents* source,
    const content::OpenURLParams& params,
    base::OnceCallback<void(content::NavigationHandle&)>
        navigation_handle_callback) {
  if (!source) {
    return nullptr;
  }
  source->GetController().LoadURLWithParams(
      content::NavigationController::LoadURLParams(params));
  return source;
}

content::WebContents* MiruTab::AddNewContents(
    content::WebContents* /*source*/,
    std::unique_ptr<content::WebContents> new_contents,
    const GURL& target_url,
    WindowOpenDisposition /*disposition*/,
    const blink::mojom::WindowFeatures& /*window_features*/,
    bool /*user_gesture*/,
    bool* was_blocked) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  if (!new_contents) {
    if (was_blocked) {
      *was_blocked = true;
    }
    return nullptr;
  }
  content::WebContents* raw_wc = new_contents.get();
  const int64_t adopt_id = NextAdoptId()++;
  PendingAdoptions()[adopt_id] = std::move(new_contents);

  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeAdoptPopupTab(
      env, java_tab_, static_cast<jlong>(adopt_id),
      base::android::ConvertUTF8ToJavaString(
          env, target_url.is_valid() ? target_url.spec() : std::string()));

  if (PendingAdoptions().erase(adopt_id) > 0) {
    if (was_blocked) {
      *was_blocked = true;
    }
    return nullptr;
  }
  return raw_wc;
}

bool MiruTab::HandleContextMenu(content::RenderFrameHost& /*render_frame_host*/,
                                const content::ContextMenuParams& params) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  const bool has_link = params.link_url.is_valid();
  const bool is_image =
      params.media_type == blink::mojom::ContextMenuDataMediaType::kImage;
  const bool is_video =
      params.media_type == blink::mojom::ContextMenuDataMediaType::kVideo;
  if (!has_link && !is_image && !is_video) {
    return false;
  }
  const int media_kind = is_image ? 1 : (is_video ? 2 : 0);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeContextMenu(
      env, java_tab_, static_cast<jint>(media_kind),
      base::android::ConvertUTF8ToJavaString(
          env, has_link ? params.link_url.spec() : std::string()),
      base::android::ConvertUTF16ToJavaString(env, params.link_text),
      base::android::ConvertUTF8ToJavaString(
          env, params.src_url.is_valid() ? params.src_url.spec() : std::string()),
      base::android::ConvertUTF16ToJavaString(
          env, params.title_text.empty() ? params.alt_text : params.title_text),
      base::android::ConvertUTF8ToJavaString(
          env, params.page_url.is_valid() ? params.page_url.spec() : std::string()),
      base::android::ConvertUTF8ToJavaString(
          env, params.frame_url.is_valid() ? params.frame_url.spec() : std::string()),
      base::android::ConvertUTF8ToJavaString(
          env, ReferrerPolicyToString(params.referrer_policy)),
      static_cast<jint>(params.x),
      static_cast<jint>(params.y));
  return true;
}

void MiruTab::ShowRepostFormWarningDialog(content::WebContents* /*source*/) {
  DCHECK_CURRENTLY_ON(content::BrowserThread::UI);
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeRepostDialog(env, java_tab_);
}

void MiruTab::RequestMediaAccessPermission(
    content::WebContents*,
    const content::MediaStreamRequest& request,
    content::MediaResponseCallback callback) {
  MiruMediaAccessHandler::Request(this, request, std::move(callback));
}

bool MiruTab::CheckMediaAccessPermission(
    content::RenderFrameHost*,
    const url::Origin& security_origin,
    blink::mojom::MediaStreamType type) {
  return MiruMediaAccessHandler::Check(this, security_origin, type);
}

content::JavaScriptDialogManager* MiruTab::GetJavaScriptDialogManager(
    content::WebContents* /*source*/) {
  return js_dialog_manager_.get();
}

void MiruTab::CloseContents(content::WebContents* /*source*/) {}

void MiruTab::EnterFullscreenModeForTab(
    content::RenderFrameHost* /*requesting_frame*/,
    const blink::mojom::FullscreenOptions& /*options*/) {
  is_fullscreen_ = true;
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeFullscreenChanged(env, java_tab_, JNI_TRUE);
}

void MiruTab::ExitFullscreenModeForTab(content::WebContents* /*web_contents*/) {
  is_fullscreen_ = false;
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeFullscreenChanged(env, java_tab_, JNI_FALSE);
}

bool MiruTab::IsFullscreenForTabOrPending(const content::WebContents*) {
  return is_fullscreen_;
}

void MiruTab::RunFileChooser(
    content::RenderFrameHost* /*render_frame_host*/,
    scoped_refptr<content::FileSelectListener> listener,
    const blink::mojom::FileChooserParams& params) {
  MiruFileChooser::Run(this, std::move(listener), params);
}

std::unique_ptr<content::ColorChooser> MiruTab::OpenColorChooser(
    content::WebContents* web_contents,
    SkColor color,
    const std::vector<blink::mojom::ColorSuggestionPtr>& /*suggestions*/) {
  return MiruFormPopups::OpenColorChooser(this, web_contents, color);
}

void MiruTab::DidReceiveFindReply(int /*request_id*/,
                                  int number_of_matches,
                                  const gfx::Rect&,
                                  int active_match_ordinal,
                                  bool final_update) {
  JNIEnv* env = base::android::AttachCurrentThread();
  Java_MiruChromiumTab_onNativeFindReply(
      env, java_tab_, static_cast<jint>(active_match_ordinal),
      static_cast<jint>(number_of_matches),
      final_update ? JNI_TRUE : JNI_FALSE);
}

// --- JNI exports ---

static jlong JNI_MiruChromiumTab_CreateTab(
    JNIEnv*,
    const base::android::JavaRef<jobject>& jcaller,
    jboolean off_the_record) {
  auto* tab = new MiruTab(jcaller, off_the_record != JNI_FALSE);
  return reinterpret_cast<jlong>(tab);
}

static jlong JNI_MiruChromiumTab_CreateAdoptedTab(
    JNIEnv*,
    const base::android::JavaRef<jobject>& jcaller,
    jlong adopt_id) {
  auto it = PendingAdoptions().find(static_cast<int64_t>(adopt_id));
  CHECK(it != PendingAdoptions().end());
  std::unique_ptr<content::WebContents> wc = std::move(it->second);
  PendingAdoptions().erase(it);
  auto* tab = new MiruTab(jcaller, std::move(wc));
  return reinterpret_cast<jlong>(tab);
}

static void JNI_MiruChromiumTab_ResolveHttpAuth(
    JNIEnv* env,
    jlong auth_id,
    jboolean submit,
    const base::android::JavaRef<jstring>& jusername,
    const base::android::JavaRef<jstring>& jpassword) {
  const std::u16string username =
      jusername.is_null() ? std::u16string()
                          : base::android::ConvertJavaStringToUTF16(env, jusername);
  const std::u16string password =
      jpassword.is_null() ? std::u16string()
                          : base::android::ConvertJavaStringToUTF16(env, jpassword);
  MiruLoginDelegate::Resolve(static_cast<int64_t>(auth_id), submit != JNI_FALSE,
                             username, password);
}

}  // namespace miru

DEFINE_JNI(MiruChromiumTab)
