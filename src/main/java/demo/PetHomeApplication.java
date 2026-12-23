package demo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication @RestController @RequestMapping("/api")
public class PetHomeApplication {
 private static final Map<String,List<String>> FIELDS=Map.of(
  "pet_rooms",List.of("room_no","room_type","capacity","daily_fee"),
  "pets",List.of("name","species","breed","age","gender","owner_name","owner_phone"),
  "adoption_requests",List.of("pet_id","applicant","phone","reason"),
  "boarding_orders",List.of("pet_id","room_id","owner_name","contact","check_in","check_out"),
  "supplies",List.of("name","category","price","stock"),
  "purchase_orders",List.of("supply_id","buyer","contact","quantity"),
  "pet_reports",List.of("pet_id","reporter","report_type","content","reported_on")
 );
 private final JdbcTemplate db;
 public PetHomeApplication(JdbcTemplate db){this.db=db;}
 public static void main(String[] args){SpringApplication.run(PetHomeApplication.class,args);}

 @GetMapping("/{module}") List<Map<String,Object>> list(@PathVariable String module){fields(module);return db.queryForList("SELECT * FROM "+module+" ORDER BY id DESC");}
 @PostMapping("/{module}") @ResponseStatus(HttpStatus.CREATED) @Transactional void create(@PathVariable String module,@RequestBody Map<String,Object> in){if(module.equals("purchase_orders")){purchase(in);return;}List<String> cols=fields(module);List<Object> vals=values(module,cols,in);verify(module,vals);String marks=String.join(",",Collections.nCopies(cols.size(),"?"));db.update("INSERT INTO "+module+" ("+String.join(",",cols)+") VALUES ("+marks+")",vals.toArray());}
 @PutMapping("/{module}/{id}") void edit(@PathVariable String module,@PathVariable long id,@RequestBody Map<String,Object> in){if(module.equals("purchase_orders"))throw error(HttpStatus.METHOD_NOT_ALLOWED,"订单请使用取消流程修改库存");List<String> cols=fields(module);List<Object> vals=values(module,cols,in);verify(module,vals);vals.add(id);String set=String.join(",",cols.stream().map(c->c+"=?").toList());changed(db.update("UPDATE "+module+" SET "+set+" WHERE id=? AND "+guard(module),vals.toArray()),module,id);}
 @DeleteMapping("/{module}/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void remove(@PathVariable String module,@PathVariable long id){if(module.equals("purchase_orders"))throw error(HttpStatus.METHOD_NOT_ALLOWED,"订单请使用取消流程恢复库存");fields(module);changed(db.update("DELETE FROM "+module+" WHERE id=? AND "+guard(module),id),module,id);}

 record Review(String status){}
 @PostMapping("/adoption_requests/{id}/review") @Transactional void reviewAdoption(@PathVariable long id,@RequestBody Review in){if(!List.of("APPROVED","REJECTED").contains(in.status()))throw error(HttpStatus.BAD_REQUEST,"领养审核结果无效");Map<String,Object> row=row("adoption_requests",id);long pet=((Number)row.get("pet_id")).longValue();changed(db.update("UPDATE adoption_requests SET status=? WHERE id=? AND status='PENDING'",in.status(),id),"adoption_requests",id);if(in.status().equals("APPROVED")){changed(db.update("UPDATE pets SET status='ADOPTED',room_id=NULL WHERE id=? AND status='AVAILABLE'",pet),"pets",pet);}}
 @PostMapping("/boarding_orders/{id}/review") @Transactional void reviewBoarding(@PathVariable long id,@RequestBody Review in){if(!List.of("APPROVED","REJECTED").contains(in.status()))throw error(HttpStatus.BAD_REQUEST,"寄养审核结果无效");Map<String,Object> r=row("boarding_orders",id);long room=((Number)r.get("room_id")).longValue(),pet=((Number)r.get("pet_id")).longValue();LocalDate from=(LocalDate)r.get("check_in"),to=(LocalDate)r.get("check_out");if(in.status().equals("APPROVED"))checkRoom(room,pet,from,to);changed(db.update("UPDATE boarding_orders SET status=? WHERE id=? AND status='PENDING'",in.status(),id),"boarding_orders",id);}
 @PostMapping("/boarding_orders/{id}/checkout") void checkout(@PathVariable long id){changed(db.update("UPDATE boarding_orders SET status='COMPLETED' WHERE id=? AND status='APPROVED'",id),"boarding_orders",id);}
 record Room(Long room_id){}
 @PostMapping("/pets/{id}/assign-room") void assignRoom(@PathVariable long id,@RequestBody Room in){long room=identifier(in.room_id());Map<String,Object> pet=row("pets",id);if(!"AVAILABLE".equals(pet.get("status")))throw error(HttpStatus.CONFLICT,"已领养宠物不能安排房间");checkRoom(room,id,null,null);changed(db.update("UPDATE pets SET room_id=? WHERE id=?",room,id),"pets",id);}
 @PostMapping("/pets/{id}/release-room") void releaseRoom(@PathVariable long id){changed(db.update("UPDATE pets SET room_id=NULL WHERE id=? AND room_id IS NOT NULL",id),"pets",id);}
 @PostMapping("/purchase_orders/{id}/pay") void pay(@PathVariable long id){changed(db.update("UPDATE purchase_orders SET status='PAID' WHERE id=? AND status='PLACED'",id),"purchase_orders",id);}
 @PostMapping("/purchase_orders/{id}/fulfill") void fulfill(@PathVariable long id){changed(db.update("UPDATE purchase_orders SET status='COMPLETED' WHERE id=? AND status='PAID'",id),"purchase_orders",id);}
 @PostMapping("/purchase_orders/{id}/cancel") @Transactional void cancel(@PathVariable long id){Map<String,Object> r=row("purchase_orders",id);String status=r.get("status").toString();if(!List.of("PLACED","PAID").contains(status))throw error(HttpStatus.CONFLICT,"订单当前状态不能取消");db.update("UPDATE supplies SET stock=stock+? WHERE id=?",r.get("quantity"),r.get("supply_id"));changed(db.update("UPDATE purchase_orders SET status='CANCELLED' WHERE id=? AND status=?",id,status),"purchase_orders",id);}
 record Reply(String reply){}
 @PostMapping("/pet_reports/{id}/resolve") void resolve(@PathVariable long id,@RequestBody Reply in){changed(db.update("UPDATE pet_reports SET status='RESOLVED',reply=? WHERE id=? AND status='OPEN'",text(in.reply(),1500),id),"pet_reports",id);}

 private void purchase(Map<String,Object> in){long supply=identifier(in.get("supply_id"));int qty=integer(in.get("quantity"),1,10000);Map<String,Object> item=row("supplies",supply);BigDecimal unit=(BigDecimal)item.get("price");if(db.update("UPDATE supplies SET stock=stock-? WHERE id=? AND stock>=?",qty,supply,qty)==0)throw error(HttpStatus.CONFLICT,"库存不足");db.update("INSERT INTO purchase_orders(supply_id,buyer,contact,quantity,unit_price,total_amount) VALUES(?,?,?,?,?,?)",supply,text(in.get("buyer"),80),text(in.get("contact"),40),qty,unit,unit.multiply(BigDecimal.valueOf(qty)));}
 private void verify(String module,List<Object> v){switch(module){case "adoption_requests"->{exists("pets",(Long)v.get(0));if(!"AVAILABLE".equals(row("pets",(Long)v.get(0)).get("status")))throw error(HttpStatus.CONFLICT,"当前宠物不可申请领养");}case "boarding_orders"->{exists("pets",(Long)v.get(0));exists("pet_rooms",(Long)v.get(1));if(!"AVAILABLE".equals(row("pets",(Long)v.get(0)).get("status")))throw error(HttpStatus.CONFLICT,"当前宠物不可寄养");if(((LocalDate)v.get(5)).isBefore((LocalDate)v.get(4)))throw error(HttpStatus.BAD_REQUEST,"离店日期不能早于入住日期");}case "pet_reports"->exists("pets",(Long)v.get(0));case "purchase_orders"->exists("supplies",(Long)v.get(0));}}
 private void checkRoom(long room,long pet,LocalDate from,LocalDate to){Map<String,Object> r=row("pet_rooms",room);int capacity=((Number)r.get("capacity")).intValue();int occupied=db.queryForObject("SELECT COUNT(*) FROM pets WHERE room_id=? AND id<>? AND status='AVAILABLE'",Integer.class,room,pet);if(from!=null){int samePet=db.queryForObject("SELECT COUNT(*) FROM boarding_orders WHERE pet_id=? AND status='APPROVED' AND check_in<=? AND check_out>=?",Integer.class,pet,to,from);if(samePet>0)throw error(HttpStatus.CONFLICT,"该宠物在所选日期已有寄养安排");occupied+=db.queryForObject("SELECT COUNT(*) FROM boarding_orders WHERE room_id=? AND pet_id<>? AND status='APPROVED' AND check_in<=? AND check_out>=?",Integer.class,room,pet,to,from);}if(occupied>=capacity)throw error(HttpStatus.CONFLICT,"房间已满");}
 private List<Object> values(String module,List<String> cols,Map<String,Object> in){List<Object> out=new ArrayList<>();for(String c:cols){Object v=in.get(c);out.add(switch(c){case "pet_id","room_id","supply_id"->identifier(v);case "age"->integer(v,0,100);case "capacity"->integer(v,1,1000);case "stock"->integer(v,0,100000);case "quantity"->integer(v,1,10000);case "price","daily_fee"->money(v);case "check_in","check_out","reported_on"->date(v);case "name"->text(v,120);case "owner_name","applicant","buyer","reporter","organizer"->text(v,80);case "phone","owner_phone","contact","gender"->text(v,40);case "room_no"->text(v,80);case "room_type","species","category","report_type"->text(v,80);case "breed"->text(v,100);case "title"->text(v,150);case "reason"->text(v,1200);default->text(v,1500);});}return out;}
 private String guard(String module){return switch(module){case "adoption_requests","boarding_orders","pet_reports"->"status IN ('PENDING','OPEN')";case "purchase_orders"->"status='PLACED'";default->"1=1";};}
 private List<String> fields(String m){List<String> f=FIELDS.get(m);if(f==null)throw error(HttpStatus.NOT_FOUND,"模块不存在");return f;}
 private Map<String,Object> row(String table,long id){fields(table);try{return db.queryForMap("SELECT * FROM "+table+" WHERE id=?",id);}catch(Exception e){throw error(HttpStatus.NOT_FOUND,"记录不存在");}}
 private void exists(String table,long id){if(db.queryForList("SELECT id FROM "+table+" WHERE id=?",id).isEmpty())throw error(HttpStatus.BAD_REQUEST,"关联记录不存在");}
 private long identifier(Object v){try{long n=Long.parseLong(String.valueOf(v));if(n>0)return n;}catch(Exception ignored){}throw error(HttpStatus.BAD_REQUEST,"请选择有效关联记录");}
 private int integer(Object v,int min,int max){try{int n=Integer.parseInt(String.valueOf(v));if(n>=min&&n<=max)return n;}catch(Exception ignored){}throw error(HttpStatus.BAD_REQUEST,"数量或年龄超出有效范围");}
 private BigDecimal money(Object v){try{BigDecimal n=new BigDecimal(String.valueOf(v));if(n.signum()>=0&&n.scale()<=2)return n;}catch(Exception ignored){}throw error(HttpStatus.BAD_REQUEST,"金额须为非负数且最多两位小数");}
 private LocalDate date(Object v){try{return LocalDate.parse(String.valueOf(v));}catch(DateTimeParseException ignored){}throw error(HttpStatus.BAD_REQUEST,"日期格式无效");}
 private String text(Object v,int max){if(v instanceof String s&&!s.isBlank()&&s.strip().length()<=max)return s.strip();throw error(HttpStatus.BAD_REQUEST,"必填文本为空或长度超限");}
 private void changed(int n,String table,long id){if(n>0)return;if(db.queryForList("SELECT id FROM "+table+" WHERE id=?",id).isEmpty())throw error(HttpStatus.NOT_FOUND,"记录不存在");throw error(HttpStatus.CONFLICT,"状态已变化或当前操作不允许");}
 private ResponseStatusException error(HttpStatus status,String message){return new ResponseStatusException(status,message);}
 @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Map<String,String>> problem(ResponseStatusException e){return ResponseEntity.status(e.getStatusCode()).body(Map.of("error",e.getReason()));}
 @ExceptionHandler(DataIntegrityViolationException.class) @ResponseStatus(HttpStatus.CONFLICT) Map<String,String> conflict(){return Map.of("error","编号重复、关联记录无效，或记录仍被引用");}
}
