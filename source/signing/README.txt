本包测试签名：
keystore: qsh_test.keystore
alias: qsh
storepass / keypass: qshpass

最终 APK 就是用这个签名。保留它可以方便别人直接构建可覆盖安装的更新。
如果不想公开私钥，删除本目录并换成自己的签名；换签名后需要先卸载旧版才能安装。
