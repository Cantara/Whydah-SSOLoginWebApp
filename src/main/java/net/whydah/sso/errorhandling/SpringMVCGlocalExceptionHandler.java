package net.whydah.sso.errorhandling;

import java.io.PrintWriter;
import java.io.StringWriter;

import javax.ws.rs.WebApplicationException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletRequest;
import net.whydah.sso.dao.SessionDao;


@ControllerAdvice
public class SpringMVCGlocalExceptionHandler {


	@ExceptionHandler(AppException.class)
	public ResponseEntity handleAppException(AppException ex) {
		return new ResponseEntity<String>(ExceptionConfig.handleSecurity(new ErrorMessage(ex)).toString(), ex.getStatus());
	}

	@ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
	public Object handleNotFound(Exception ex, HttpServletRequest request){
		if (wantsHtml(request)) {
			// A person who mistyped an address gets a page, not server internals.
			ModelAndView mv = new ModelAndView("notfound");
			mv.setStatus(HttpStatus.NOT_FOUND);
			try {
				ExtendedModelMap m = new ExtendedModelMap();
				SessionDao.instance.addModel_LOGO_URL(m);
				mv.addAllObjects(m);
			} catch (RuntimeException | Error ignored) {
				// the page has its own fallback logo
			}
			return mv;
		}
		ErrorMessage em;
		if (ex instanceof NoHandlerFoundException n) {
			em = new ErrorMessage(n);
		} else {
			em = new ErrorMessage();
			em.setStatus(HttpStatus.NOT_FOUND.value());
			em.setCode(HttpStatus.NOT_FOUND.value());
			em.setMessage("Not found");
			em.setLink("");
			em.setDeveloperMessage("");
		}
		return new ResponseEntity<String>(ExceptionConfig.handleSecurity(em).toString(), HttpStatus.NOT_FOUND);
	}

	static boolean wantsHtml(HttpServletRequest request) {
		String accept = request == null ? null : request.getHeader("Accept");
		return accept != null && accept.contains("text/html");
	}

	@ExceptionHandler(Throwable.class)
	public ResponseEntity handle(Throwable ex){
		return toResponse(ex);
	}

	private ResponseEntity toResponse(Throwable ex) {

		ErrorMessage errorMessage = new ErrorMessage();		
		setHttpStatus(ex, errorMessage);
		errorMessage.setCode(9999);
		errorMessage.setMessage(ex.getMessage());
		StringWriter errorStackTrace = new StringWriter();
		ex.printStackTrace(new PrintWriter(errorStackTrace));
		errorMessage.setDeveloperMessage(errorStackTrace.toString());
		errorMessage.setLink("");
		errorMessage = ExceptionConfig.handleSecurity(errorMessage);
		return new ResponseEntity<String>(errorMessage.toString(), HttpStatus.NOT_FOUND);

	}

	private void setHttpStatus(Throwable ex, ErrorMessage errorMessage) {
		if(ex instanceof WebApplicationException exception ) { 
			errorMessage.setStatus(exception.getResponse().getStatus());
		} else {
			errorMessage.setStatus(HttpStatus.INTERNAL_SERVER_ERROR.value()); //defaults to internal server error 500
		}
	}


}
