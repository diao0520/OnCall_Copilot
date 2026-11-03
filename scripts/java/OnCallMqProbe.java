import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.tools.admin.DefaultMQAdminExt;

public class OnCallMqProbe {
 public static void main(String[] args) throws Exception {
  String namesrv=args[1],topic=args[2],key=args[3];
  if(args[0].equals("send")){
   var producer=new DefaultMQProducer("oncall-validation-"+UUID.randomUUID());
   producer.setNamesrvAddr(namesrv);producer.setInstanceName(UUID.randomUUID().toString());producer.setRetryTimesWhenSendFailed(0);
   try{producer.start();var result=producer.send(new Message(topic,"ALERT_RECEIVED",key,args[4].getBytes(StandardCharsets.UTF_8)),5000);System.out.println("ONCALL_SEND_STATUS="+result.getSendStatus());}
   finally{producer.shutdown();}
  }else{
   var admin=new DefaultMQAdminExt();admin.setNamesrvAddr(namesrv);admin.setInstanceName(UUID.randomUUID().toString());
   try{admin.start();int count=0;try{count=admin.queryMessage(topic,key,10,0,Long.MAX_VALUE).getMessageList().size();}catch(org.apache.rocketmq.client.exception.MQClientException e){if(e.getResponseCode()!=208&&e.getResponseCode()!=17)throw e;}System.out.println("ONCALL_QUERY_COUNT="+count);}
   finally{admin.shutdown();}
  }
 }
}
