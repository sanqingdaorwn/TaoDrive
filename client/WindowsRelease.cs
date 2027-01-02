using System;
using System.IO;
using System.Text;
using System.Globalization;
using System.Security.Cryptography;
using System.Text.RegularExpressions;

namespace TaoClient {
    // The digest is signed on the release machine. The NAS may edit the notes,
    // but cannot sign a new program, relabel an old one or redirect the download.
    public sealed class WindowsRelease {
        public const int Build=27;
        public const string Current="0.9.18",Product="cn.taodrive.windows.x64";
        const string PublicModulus="4s3RR15/zejzkkl97vJnT0A9GbQr7gWkWiRWdvE2HtsIz6s43oWafiB3OSM3BwGa7QIphfxyL6iYWHoDxSsPv7Fds1BIBKsB/9GeYsUh36BYeE5VOwod5CfnxLzqXcP8TlK3YISbCzsSGBusB+wBeRXMXqGMmzB0qDu8aRsJBzftgbxL5a+fyWVWD4RszDz4C7M1N68r2RaYscgvruVzWNrqmVfKIfqhEDwOBmSku9XV4u9mZR+5Ccox/f4wDZJpuHzu57b65ume04etNN/iPs/MueK0hYMyRyWxXMfjlpvR5vUqkdQonLJ5UobHPP+E+TX+Z2Cbn4kfcOorztqg7ZY6Jp4yHN/WfgGOLaWMkG9FoZYESbFMm2xm8PQ4+gB52bYUUrNNa3QTFu6/HM7URSNPLJ8ioasnseA4jjlAN/fLdqapPSqoAu+gFHN3DKafACeS7eDNNgqGiWWCw9NrGKUP47vrdr4HVde4D7wU0HfA3FRJtoo8m/nlEVcH5fqp";
        public string Package{get;set;}
        public string Name{get;set;}
        public string SHA256{get;set;}
        public string Signature{get;set;}
        public string Notes{get;set;}
        public int Version{get;set;}
        public long Size{get;set;}
        public void Validate(){
            if(Package!=Product||Version<=0||Size<=0||Size>128L*1024*1024||
                !Regex.IsMatch(Name??"",@"\A[0-9]{1,4}\.[0-9]{1,4}\.[0-9]{1,4}\z")||
                !Regex.IsMatch(SHA256??"",@"\A[a-f0-9]{64}\z")||String.IsNullOrEmpty(Signature)||Signature.Length!=512||
                (Notes??"").Length>3000)throw new InvalidDataException("Windows 更新清单无效。");
            byte[] body=Encoding.UTF8.GetBytes(String.Join("\n",new[]{Package,Name,Version.ToString(CultureInfo.InvariantCulture),Size.ToString(CultureInfo.InvariantCulture),SHA256}));
            using(var key=new RSACryptoServiceProvider(new CspParameters(24){Flags=CspProviderFlags.CreateEphemeralKey})){
                key.PersistKeyInCsp=false;
                key.ImportParameters(new RSAParameters{Modulus=Convert.FromBase64String(PublicModulus),Exponent=new byte[]{1,0,1}});
                if(!key.VerifyData(body,CryptoConfig.MapNameToOID("SHA256"),Convert.FromBase64String(Signature)))
                    throw new InvalidDataException("更新签名不匹配，已拒绝该安装包。");
            }
        }
        public bool Newer(){return Version>Build&&new System.Version(Name)>new System.Version(Current);}
        public void Verify(Stream stream){
            Validate();
            if(stream.Length!=Size)throw new InvalidDataException("安装包大小与签名记录不符。");
            stream.Position=0;
            using(var sha=System.Security.Cryptography.SHA256.Create()){
                if(BitConverter.ToString(sha.ComputeHash(stream)).Replace("-","").ToLowerInvariant()!=SHA256)
                    throw new InvalidDataException("安装包内容不完整，请重新下载。");
            }
        }
    }
}