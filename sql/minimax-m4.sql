-- Optional direct MiniMax China text model. Leave existing site registrations untouched.
SET NAMES utf8mb4 COLLATE utf8mb4_general_ci;
START TRANSACTION;

SET @m4_capability = '{
  "inputModalities":["text"],"allowedInputs":["text"],"supportsTextInput":true,
  "supportsSystemPrompt":true,"supportsImageInput":false,"supportsVideoInput":false,
  "supportsAudioInput":false,"supportsStreaming":true,"supportsToolCalling":false,
  "supportsStructuredOutput":false,"supportsReasoning":true,"supportsReasoningDisable":false,
  "defaultReasoningEnabled":true,"defaultReasoningLevel":"max","reasoningApiStyle":"OPENAI",
  "allowedReasoningLevels":["low","medium","high","xhigh","max"],"contextWindowTokens":1000000,
  "outputTokenApiField":"max_completion_tokens"
}';
SET @m4_billing = '{
  "mode":"SKU","meterType":"TOKEN","chargeType":"TEXT","priceCurrency":"CNY",
  "preHold":true,"matchStrategy":"FIRST_HIT","params":[],
  "skus":[{"skuCode":"MINIMAX_M4_TEXT","skuName":"MiniMax M4","priority":1,"enabled":true,
    "match":{},"inputPricePerMillion":5.00,"cachedInputPricePerMillion":0.30,
    "outputPricePerMillion":20.00,"reasoningPricePerMillion":20.00}],
  "settleRule":{"settleMode":"REFUND_ONLY","allowRefund":true,"allowExtraCharge":false,
    "usageSource":"PROVIDER_USAGE","requireProviderUsage":true}
}';
SET @m4_presentation = '{
  "supportsTextInput":true,"supportsSystemPrompt":true,"supportsImageInput":false,
  "supportsMultiImageInput":false,"maxOutputCount":1,"defaultOutputCount":1
}';

INSERT INTO aid_ai_model
  (provider_id, model_code, real_model_code, model_name, model_type, generate_mode, protocol,
   api_suffix, status, del_flag, create_time, create_by, billing_mode, billing_rule_json,
   billing_version, billing_multiplier, official_price_url, is_free, supports_text_input,
   supports_system_prompt, supports_image_input, supports_multi_image_input, capability_inited, capability_json)
SELECT p.id, 'MiniMax-M4', 'MiniMax-M4', 'MiniMax M4', 'text', 'text', 'openai-compatible-text',
   '/v1/chat/completions', '1', '0', NOW(), 'system', 'SKU', @m4_billing, 1, 1,
   'https://platform.minimax.cn/docs/pricing/overview', 0, 1, 1, 0, 0, 1, @m4_capability
FROM aid_ai_provider p
WHERE p.provider_code='minimax' AND p.del_flag='0'
  AND NOT EXISTS (SELECT 1 FROM aid_ai_model WHERE model_code='MiniMax-M4');

-- Create child records only for the model inserted by this transaction.
SET @m4_id = IF(ROW_COUNT() = 1, LAST_INSERT_ID(), NULL);
INSERT INTO aid_ai_model_capability
  (model_id, capability_code, generate_mode, definition_json, sort_order, create_time, create_by)
SELECT @m4_id, 'text', 'text', JSON_OBJECT(
  'code','text','label','文本生成','generateMode','text','enabled',CAST('true' AS JSON),
  'defaultCapability',CAST('true' AS JSON),'evidenceStatus','OFFICIAL',
  'sourceUrls',JSON_ARRAY('https://platform.minimaxi.com/docs/api-reference/text-openai-api'),
  'parameters',JSON_ARRAY(),'presentation',CAST(@m4_presentation AS JSON)), 0, NOW(), 'system'
FROM DUAL WHERE @m4_id IS NOT NULL;

INSERT INTO aid_ai_model_protocol_binding
  (model_id, capability_code, binding_code, protocol, definition_json, sort_order, create_time, create_by)
SELECT @m4_id, 'text', 'minimax_chat', 'openai-compatible-text', JSON_OBJECT(
  'code','minimax_chat','protocol','openai-compatible-text','apiSuffix','/v1/chat/completions',
  'upstreamModel','MiniMax-M4','enabled',CAST('true' AS JSON),'defaultBinding',CAST('true' AS JSON),
  'costCredits',0,'billingMode','SKU','billingRule',CAST(@m4_billing AS JSON),
  'capability',CAST(@m4_capability AS JSON),'presentation',CAST(@m4_presentation AS JSON),
  'fixedParameters',JSON_OBJECT(),'parameterMapping',JSON_OBJECT()), 0, NOW(), 'system'
FROM DUAL WHERE @m4_id IS NOT NULL;
COMMIT;
