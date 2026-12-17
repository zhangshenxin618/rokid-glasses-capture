package org.aixr.rokid.phone

import java.net.URL

/** API key is user-provided and lives only in process memory. */
object ModelGateway {
    @Volatile var apiKey=""
    fun validate(base:String,model:String) {
        val u=URL(base)
        require(u.protocol=="https"&&u.host.isNotBlank()&&u.userInfo==null&&u.query==null&&u.ref==null){"服务地址必须为HTTPS基础地址，不含账号、查询参数或片段"}
        require(!u.path.trimEnd('/').endsWith("/responses")&&!u.path.trimEnd('/').endsWith("/chat/completions")){"请填写基础地址，不包含具体接口路径"}
        require(model.isNotBlank()&&model.length<=200&&model.none{it=='\r'||it=='\n'}){"请填写有效的模型名称"}
    }
}
